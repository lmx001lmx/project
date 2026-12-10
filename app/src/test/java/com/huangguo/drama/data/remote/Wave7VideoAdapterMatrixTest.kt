package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.CustomApiTemplate
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class Wave7VideoAdapterMatrixTest {

    private lateinit var server: MockWebServer
    private lateinit var support: HttpAdapterSupport
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        support = HttpAdapterSupport(OkHttpClient())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    // -------------------------------------------------------------------------
    // 1. VideoProviderCapabilities & backward-compatible model fields
    // -------------------------------------------------------------------------

    @Test
    fun `provider capability matrix covers all providers with accurate flags`() {
        val seedance = VideoProviderType.SEEDANCE.capabilities()
        assertTrue(seedance.supportsLastFrame)
        assertTrue(seedance.supportsMultiRef)
        assertEquals(4, seedance.maxReferenceImages)
        assertTrue(seedance.supportsSeed)
        assertTrue(seedance.supportsAudio)
        assertTrue(seedance.lastFrameExclusiveWithMultiRef)
        assertTrue(seedance.supportedResolutions.contains("1080p"))

        val kling = VideoProviderType.KLING.capabilities()
        assertTrue(kling.supportsLastFrame)
        assertTrue(kling.supportsMultiRef)
        assertEquals(4, kling.maxReferenceImages)
        assertTrue(kling.supportsNegativePrompt)
        assertFalse(kling.supportsSeed)
        assertTrue(kling.lastFrameExclusiveWithMultiRef)
        assertEquals(listOf(5, 10), kling.supportedDurations)

        val hailuo = VideoProviderType.HAILUO.capabilities()
        assertFalse(hailuo.supportsLastFrame)
        assertFalse(hailuo.supportsMultiRef)
        assertEquals(0, hailuo.maxReferenceImages)
        assertEquals(listOf(6, 10), hailuo.supportedDurations)
        assertEquals(listOf("768p", "1080p"), hailuo.supportedResolutions)

        val wanx = VideoProviderType.WANX.capabilities()
        assertFalse(wanx.supportsLastFrame)
        assertTrue(wanx.supportsNegativePrompt)
        assertTrue(wanx.supportsSeed)
        assertTrue(wanx.supportedResolutions.containsAll(listOf("480p", "720p", "1080p")))

        val runway = VideoProviderType.RUNWAY.capabilities()
        assertFalse(runway.supportsLastFrame)
        assertTrue(runway.supportsSeed)
        assertEquals(listOf(5, 10), runway.supportedDurations)

        val custom = VideoProviderType.CUSTOM_REST.capabilities()
        assertTrue(custom.supportsLastFrame)
        assertTrue(custom.supportsNegativePrompt)
        assertTrue(custom.supportsSeed)
        assertTrue(custom.supportsAudio)
        assertTrue(custom.supportsCameraControl)

        val local = VideoProviderType.LOCAL_DEMO.capabilities()
        assertFalse(local.supportsLastFrame)
        assertTrue(local.supportsCameraControl)
        assertTrue(local.supportedDurations.isNotEmpty())

        // Every enum value must produce a non-empty capability declaration
        VideoProviderType.entries.forEach { provider ->
            val cap = provider.capabilities()
            assertTrue("supportedDurations must not be empty for $provider", cap.supportedDurations.isNotEmpty())
            assertTrue("supportedResolutions must not be empty for $provider", cap.supportedResolutions.isNotEmpty())
        }
    }

    @Test
    fun `request and ledger models retain strict backward-compatible defaults`() {
        val req = VideoGenerationRequest(shotId = "s_default", prompt = "测试镜头")
        assertNull(req.seed)
        assertNull(req.fps)
        assertNull(req.cfgScale)

        val ledger = ActualCostLedgerEntry(
            id = "led_1",
            timestamp = 1700000000L,
            shotId = "s1",
            providerId = "seedance",
            providerName = "Seedance",
            modelName = "doubao-seedance-1-0-pro-250528",
            action = "SUBMIT",
            durationSeconds = 5,
            amountCny = 1.5
        )
        assertEquals("VIDEO", ledger.stage)
        assertEquals("", ledger.projectId)
        assertEquals("", ledger.episodeId)
        assertEquals(0.0, ledger.quantity, 0.0001)
        assertEquals("sec", ledger.unit)

        // Old serialized JSON without new fields must still deserialize cleanly
        val legacyLedgerJson = """
            {
              "id":"led_legacy",
              "timestamp":1700000001,
              "shotId":"s2",
              "providerId":"kling",
              "providerName":"可灵AI",
              "modelName":"kling-v2-master",
              "action":"SUBMIT",
              "durationSeconds":5,
              "amountCny":2.0
            }
        """.trimIndent()
        val decoded = json.decodeFromString(ActualCostLedgerEntry.serializer(), legacyLedgerJson)
        assertEquals("VIDEO", decoded.stage)
        assertEquals("", decoded.projectId)
        assertEquals("", decoded.episodeId)
        assertEquals(0.0, decoded.quantity, 0.0001)
        assertEquals("sec", decoded.unit)
    }

    // -------------------------------------------------------------------------
    // 2. KlingVideoAdapter P0-B1 lastFrame precedence & resolution priority
    // -------------------------------------------------------------------------

    @Test
    fun `kling forces image2video with image and image_tail when lastFrameUrl is present even with 2+ refs`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"code":0,"data":{"task_id":"kling_fl_1"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"code":0,"data":{"task_id":"kling_multi_2"}}"""))

        val adapter = KlingVideoAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.KLING,
            baseUrl = server.url("").toString(),
            apiKey = "ak_test",
            secondaryKey = "sk_test",
            defaultResolution = "720p"
        )

        // Case A: lastFrameUrl is non-blank AND 3 referenceImageUrls -> MUST use image2video, NOT multi-image2video
        val flSub = adapter.submitTask(
            cfg,
            VideoGenerationRequest(
                shotId = "s_fl",
                prompt = "首尾帧连贯转场",
                resolution = "1080p",
                firstFrameUrl = "https://cdn.example.com/first.jpg",
                lastFrameUrl = "https://cdn.example.com/last.jpg",
                referenceImageUrls = listOf(
                    "https://cdn.example.com/ref1.jpg",
                    "https://cdn.example.com/ref2.jpg",
                    "https://cdn.example.com/ref3.jpg"
                )
            )
        )
        assertTrue(flSub.pollEndpointHint.endsWith("/v1/videos/image2video/kling_fl_1"))
        val flReq = server.takeRequest()
        assertEquals("/v1/videos/image2video", flReq.path)
        val flBody = json.parseToJsonElement(flReq.body.readUtf8()).jsonObject
        assertEquals("https://cdn.example.com/first.jpg", flBody["image"]!!.jsonPrimitive.content)
        assertEquals("https://cdn.example.com/last.jpg", flBody["image_tail"]!!.jsonPrimitive.content)
        assertNull(flBody["image_list"])
        // request.resolution = 1080p overrides config.defaultResolution = 720p
        assertEquals("pro", flBody["mode"]!!.jsonPrimitive.content)

        // Case B: lastFrameUrl is blank AND 2 referenceImageUrls -> multi-image2video
        val multiSub = adapter.submitTask(
            cfg.copy(defaultResolution = "1080p"),
            VideoGenerationRequest(
                shotId = "s_multi",
                prompt = "双角色参考图",
                resolution = "", // blank falls back to config.defaultResolution = 1080p
                firstFrameUrl = "https://cdn.example.com/first.jpg",
                lastFrameUrl = "",
                referenceImageUrls = listOf(
                    "https://cdn.example.com/ref1.jpg",
                    "https://cdn.example.com/ref2.jpg"
                )
            )
        )
        assertTrue(multiSub.pollEndpointHint.endsWith("/v1/videos/multi-image2video/kling_multi_2"))
        val multiReq = server.takeRequest()
        assertEquals("/v1/videos/multi-image2video", multiReq.path)
        val multiBody = json.parseToJsonElement(multiReq.body.readUtf8()).jsonObject
        assertNull(multiBody["image"])
        assertNull(multiBody["image_tail"])
        assertEquals(3, multiBody["image_list"]!!.jsonArray.size)
        assertEquals("pro", multiBody["mode"]!!.jsonPrimitive.content)
    }

    // -------------------------------------------------------------------------
    // 3. VolcengineSeedanceAdapter mutual exclusion & seed passthrough
    // -------------------------------------------------------------------------

    @Test
    fun `seedance excludes reference_image when lastFrameUrl is present and passes seed when non-null`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"cgt-fl-1"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"cgt-ref-2"}"""))

        val adapter = VolcengineSeedanceAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.SEEDANCE,
            baseUrl = server.url("/api/v3").toString(),
            apiKey = "volc_key"
        )

        // Case A: first + last frame + referenceImageUrls + seed -> NO reference_image, seed present
        adapter.submitTask(
            cfg,
            VideoGenerationRequest(
                shotId = "s_seed_fl",
                prompt = "首尾帧转场",
                firstFrameUrl = "https://cdn.example.com/f1.jpg",
                lastFrameUrl = "https://cdn.example.com/f2.jpg",
                referenceImageUrls = listOf(
                    "https://cdn.example.com/char1.jpg",
                    "https://cdn.example.com/char2.jpg"
                ),
                seed = 424242L
            )
        )
        val req1 = server.takeRequest()
        val body1 = json.parseToJsonElement(req1.body.readUtf8()).jsonObject
        assertEquals(424242L, body1["seed"]!!.jsonPrimitive.long)
        val content1 = body1["content"]!!.jsonArray
        assertEquals(3, content1.size) // text + first_frame + last_frame ONLY
        val roles1 = content1.mapNotNull { it.jsonObject["role"]?.jsonPrimitive?.content }
        assertEquals(listOf("first_frame", "last_frame"), roles1)
        assertFalse(roles1.contains("reference_image"))

        // Case B: no lastFrameUrl, with referenceImageUrls, seed = null -> reference_image included, seed omitted
        adapter.submitTask(
            cfg,
            VideoGenerationRequest(
                shotId = "s_seed_ref",
                prompt = "多角色参考",
                firstFrameUrl = "https://cdn.example.com/f1.jpg",
                lastFrameUrl = "",
                referenceImageUrls = listOf(
                    "https://cdn.example.com/char1.jpg",
                    "https://cdn.example.com/char2.jpg"
                ),
                seed = null
            )
        )
        val req2 = server.takeRequest()
        val body2 = json.parseToJsonElement(req2.body.readUtf8()).jsonObject
        assertNull(body2["seed"])
        val content2 = body2["content"]!!.jsonArray
        assertEquals(4, content2.size) // text + first_frame + 2 reference_image
        val roles2 = content2.mapNotNull { it.jsonObject["role"]?.jsonPrimitive?.content }
        assertEquals(listOf("first_frame", "reference_image", "reference_image"), roles2)
    }

    // -------------------------------------------------------------------------
    // 4. DashScopeWanxAdapter negative_prompt, seed, resolution x aspectRatio
    // -------------------------------------------------------------------------

    @Test
    fun `dashscope wanx passes negative_prompt and seed and maps resolution by aspectRatio`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"output":{"task_id":"wan_1080"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"output":{"task_id":"wan_480"}}"""))

        val adapter = DashScopeWanxAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.WANX,
            baseUrl = server.url("").toString(),
            apiKey = "sk-dash",
            defaultResolution = "480p"
        )

        // 1080p x 16:9 + negative_prompt + seed
        adapter.submitTask(
            cfg,
            VideoGenerationRequest(
                shotId = "s_wan_1080",
                prompt = "电影级航拍",
                negativePrompt = "水印, 模糊",
                aspectRatio = "16:9",
                resolution = "1080p",
                seed = 987654L
            )
        )
        val req1 = server.takeRequest()
        val body1 = json.parseToJsonElement(req1.body.readUtf8()).jsonObject
        val input1 = body1["input"]!!.jsonObject
        val params1 = body1["parameters"]!!.jsonObject
        assertEquals("水印, 模糊", input1["negative_prompt"]!!.jsonPrimitive.content)
        assertEquals("1920*1080", params1["size"]!!.jsonPrimitive.content)
        assertEquals(987654L, params1["seed"]!!.jsonPrimitive.long)

        // Blank request.resolution falls back to config.defaultResolution = 480p x 9:16, blank negativePrompt, null seed
        adapter.submitTask(
            cfg,
            VideoGenerationRequest(
                shotId = "s_wan_480",
                prompt = "竖屏快速预览",
                negativePrompt = "",
                aspectRatio = "9:16",
                resolution = "",
                seed = null
            )
        )
        val req2 = server.takeRequest()
        val body2 = json.parseToJsonElement(req2.body.readUtf8()).jsonObject
        val input2 = body2["input"]!!.jsonObject
        val params2 = body2["parameters"]!!.jsonObject
        assertNull(input2["negative_prompt"])
        assertEquals("480*832", params2["size"]!!.jsonPrimitive.content)
        assertNull(params2["seed"])

        // Direct mapping checks
        assertEquals("1080*1920", adapter.resolveSize("1080p", "9:16"))
        assertEquals("1440*1440", adapter.resolveSize("1080p", "1:1"))
        assertEquals("1280*720", adapter.resolveSize("720p", "16:9"))
        assertEquals("720*1280", adapter.resolveSize("720p", "9:16"))
        assertEquals("960*960", adapter.resolveSize("720p", "1:1"))
        assertEquals("832*480", adapter.resolveSize("480p", "16:9"))
    }

    // -------------------------------------------------------------------------
    // 5. MiniMaxHailuoAdapter & RunwayVideoAdapter resolution & seed
    // -------------------------------------------------------------------------

    @Test
    fun `hailuo and runway prioritize request resolution over config default and runway passes seed`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"task_id":"mm_1080","base_resp":{"status_code":0}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"task_id":"mm_fallback","base_resp":{"status_code":0}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"rw_1080"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"rw_720"}"""))

        val hailuo = MiniMaxHailuoAdapter(support)
        val hailuoCfg = VideoModelConfig(
            providerType = VideoProviderType.HAILUO,
            baseUrl = server.url("").toString(),
            apiKey = "mm_key",
            defaultResolution = "720p"
        )
        hailuo.submitTask(
            hailuoCfg,
            VideoGenerationRequest(shotId = "h1", prompt = "特写", resolution = "1080p")
        )
        val hBody1 = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("1080P", hBody1["resolution"]!!.jsonPrimitive.content)

        hailuo.submitTask(
            hailuoCfg.copy(defaultResolution = "1080p"),
            VideoGenerationRequest(shotId = "h2", prompt = "特写", resolution = "")
        )
        val hBody2 = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("1080P", hBody2["resolution"]!!.jsonPrimitive.content)

        val runway = RunwayVideoAdapter(support)
        val runwayCfg = VideoModelConfig(
            providerType = VideoProviderType.RUNWAY,
            baseUrl = server.url("").toString(),
            apiKey = "rw_key",
            defaultResolution = "720p"
        )
        runway.submitTask(
            runwayCfg,
            VideoGenerationRequest(
                shotId = "r1",
                prompt = "科幻城市",
                aspectRatio = "16:9",
                resolution = "1080p",
                seed = 12345L
            )
        )
        val rBody1 = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("1920:1080", rBody1["ratio"]!!.jsonPrimitive.content)
        assertEquals(12345L, rBody1["seed"]!!.jsonPrimitive.long)

        runway.submitTask(
            runwayCfg.copy(defaultResolution = "720p"),
            VideoGenerationRequest(
                shotId = "r2",
                prompt = "科幻城市",
                aspectRatio = "9:16",
                resolution = "",
                seed = null
            )
        )
        val rBody2 = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("720:1280", rBody2["ratio"]!!.jsonPrimitive.content)
        assertNull(rBody2["seed"])
    }

    // -------------------------------------------------------------------------
    // 6. CustomRestVideoAdapter new placeholders & empty frame URL pruning
    // -------------------------------------------------------------------------

    @Test
    fun `custom rest renders seed fps audio camera placeholders and strips empty image urls on T2V`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"cust_t2v"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"cust_i2v"}"""))

        val adapter = CustomRestVideoAdapter(support)
        val template = CustomApiTemplate(
            submitPath = "/v1/videos/generations",
            requestBodyTemplate = """
                {
                  "model": "{{model}}",
                  "prompt": "{{prompt}}",
                  "aspect_ratio": "{{aspect_ratio}}",
                  "duration": {{duration}},
                  "resolution": "{{resolution}}",
                  "seed": {{seed}},
                  "fps": {{fps}},
                  "generate_audio": {{generate_audio}},
                  "camera_movement": "{{camera_movement}}",
                  "image_url": "{{image_url}}",
                  "last_frame_url": "{{last_frame_url}}"
                }
            """.trimIndent()
        )
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.CUSTOM_REST,
            baseUrl = server.url("").toString(),
            apiKey = "relay_key",
            defaultResolution = "1080p",
            customTemplate = template
        )

        // T2V: empty firstFrameUrl and lastFrameUrl must be stripped from JSON body
        adapter.submitTask(
            cfg,
            VideoGenerationRequest(
                shotId = "c_t2v",
                prompt = "雨夜追逐",
                resolution = "",
                firstFrameUrl = "",
                lastFrameUrl = "",
                seed = 777L,
                fps = 24,
                generateAudio = true,
                cameraMovement = "PAN_LEFT"
            )
        )
        val t2vBody = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(777L, t2vBody["seed"]!!.jsonPrimitive.long)
        assertEquals(24, t2vBody["fps"]!!.jsonPrimitive.int)
        assertTrue(t2vBody["generate_audio"]!!.jsonPrimitive.boolean)
        assertEquals("PAN_LEFT", t2vBody["camera_movement"]!!.jsonPrimitive.content)
        assertEquals("1080p", t2vBody["resolution"]!!.jsonPrimitive.content)
        assertNull(t2vBody["image_url"])
        assertNull(t2vBody["last_frame_url"])

        // I2V + last frame: non-empty URLs preserved, null seed/fps serialized cleanly as JSON null
        adapter.submitTask(
            cfg,
            VideoGenerationRequest(
                shotId = "c_i2v",
                prompt = "首尾帧转场",
                firstFrameUrl = "https://cdn.example.com/start.jpg",
                lastFrameUrl = "https://cdn.example.com/end.jpg",
                seed = null,
                fps = null,
                generateAudio = false,
                cameraMovement = "STATIC"
            )
        )
        val i2vBody = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("https://cdn.example.com/start.jpg", i2vBody["image_url"]!!.jsonPrimitive.content)
        assertEquals("https://cdn.example.com/end.jpg", i2vBody["last_frame_url"]!!.jsonPrimitive.content)
        assertEquals("null", i2vBody["seed"]!!.jsonPrimitive.content)
        assertEquals("null", i2vBody["fps"]!!.jsonPrimitive.content)
        assertFalse(i2vBody["generate_audio"]!!.jsonPrimitive.boolean)
        assertEquals("STATIC", i2vBody["camera_movement"]!!.jsonPrimitive.content)
    }
}
