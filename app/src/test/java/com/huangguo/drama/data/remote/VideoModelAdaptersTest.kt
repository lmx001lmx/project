package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.CustomApiTemplate
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskSubmission
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class VideoModelAdaptersTest {

    private lateinit var server: MockWebServer
    private lateinit var support: HttpAdapterSupport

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

    @Test
    fun `volcengine seedance submits first frame and polls video url`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"cgt-seed-101"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"cgt-seed-101","status":"succeeded","content":{"video_url":"https://tos.example.com/a.mp4"}}"""
            )
        )

        val adapter = VolcengineSeedanceAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.SEEDANCE,
            baseUrl = server.url("/api/v3").toString(),
            modelName = "doubao-seedance-1-0-pro-250528",
            apiKey = "volc_key_123"
        )
        val req = VideoGenerationRequest(
            shotId = "s1",
            prompt = "暴雨霓虹夜",
            aspectRatio = "9:16",
            durationSeconds = 5,
            firstFrameUrl = "https://img.example.com/first.jpg"
        )

        val sub = adapter.submitTask(cfg, req)
        assertEquals("cgt-seed-101", sub.taskId)

        val recordedSubmit = server.takeRequest()
        assertEquals("/api/v3/contents/generations/tasks", recordedSubmit.path)
        assertEquals("Bearer volc_key_123", recordedSubmit.getHeader("Authorization"))
        val submitBody = recordedSubmit.body.readUtf8()
        assertTrue(submitBody.contains("first_frame"))
        assertTrue(submitBody.contains("9:16"))

        val status = adapter.pollStatus(cfg, sub)
        assertEquals(RemoteTaskPhase.SUCCEEDED, status.phase)
        assertEquals("https://tos.example.com/a.mp4", status.videoUrl)
    }

    @Test
    fun `kling signs JWT when access and secret keys provided and parses video url`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"code":0,"message":"success","data":{"task_id":"kling_88","task_status":"submitted"}}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"code":0,"data":{"task_id":"kling_88","task_status":"succeed","task_result":{"videos":[{"url":"https://kling.example.com/v.mp4"}]}}}"""
            )
        )

        val adapter = KlingVideoAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.KLING,
            baseUrl = server.url("").toString(),
            apiKey = "ak_test",
            secondaryKey = "sk_secret_test"
        )
        val sub = adapter.submitTask(
            cfg,
            VideoGenerationRequest(shotId = "s2", prompt = "剑气冲霄", aspectRatio = "9:16", durationSeconds = 5)
        )
        assertEquals("kling_88", sub.taskId)

        val req1 = server.takeRequest()
        assertEquals("/v1/videos/text2video", req1.path)
        val authHeader = req1.getHeader("Authorization").orEmpty()
        assertTrue(authHeader.startsWith("Bearer "))
        // JWT has 3 dot-separated parts
        assertEquals(3, authHeader.removePrefix("Bearer ").split(".").size)

        val status = adapter.pollStatus(cfg, sub)
        assertEquals(RemoteTaskPhase.SUCCEEDED, status.phase)
        assertEquals("https://kling.example.com/v.mp4", status.videoUrl)
    }

    @Test
    fun `kling pollStatus throws AdapterException on non-zero business error code`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"code":1004,"message":"invalid jwt token"}"""
            )
        )
        val adapter = KlingVideoAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.KLING,
            baseUrl = server.url("").toString(),
            apiKey = "ak_test",
            secondaryKey = "sk_secret_test"
        )
        try {
            adapter.pollStatus(cfg, VideoTaskSubmission(taskId = "kling_err"))
            fail("Expected AdapterException on non-zero business code")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("invalid jwt token"))
        }
    }

    @Test
    fun `minimax hailuo retrieves download url via file_id fallback`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"task_id":"mm_55","base_resp":{"status_code":0}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"task_id":"mm_55","status":"Success","file_id":"f_900"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"file":{"download_url":"https://mm.example.com/dl.mp4"}}"""))

        val adapter = MiniMaxHailuoAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.HAILUO,
            baseUrl = server.url("").toString(),
            apiKey = "mm_key"
        )
        val sub = adapter.submitTask(cfg, VideoGenerationRequest(shotId = "s3", prompt = "反转打脸"))
        val res = adapter.pollStatus(cfg, sub)

        assertEquals(RemoteTaskPhase.SUCCEEDED, res.phase)
        assertEquals("https://mm.example.com/dl.mp4", res.videoUrl)
    }

    @Test
    fun `minimax hailuo pollStatus throws on business error code and file retrieve failure`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"base_resp":{"status_code":1004,"status_msg":"login fail"}}"""
            )
        )
        val adapter = MiniMaxHailuoAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.HAILUO,
            baseUrl = server.url("").toString(),
            apiKey = "mm_key"
        )
        try {
            adapter.pollStatus(cfg, VideoTaskSubmission(taskId = "mm_err"))
            fail("Expected AdapterException on non-zero base_resp.status_code")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("login fail"))
        }

        // File retrieve HTTP 500 should throw instead of returning SUCCEEDED with empty URL
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"task_id":"mm_56","status":"Success","file_id":"f_901"}"""))
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"message":"file service down"}}"""))
        try {
            adapter.pollStatus(cfg, VideoTaskSubmission(taskId = "mm_56"))
            fail("Expected AdapterException when file retrieve fails")
        } catch (e: AdapterException) {
            assertEquals(500, e.httpCode)
        }
    }

    @Test
    fun `dashscope wanx sends async header and vertical 720x1280 size`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"output":{"task_id":"wan_1","task_status":"PENDING"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"output":{"task_id":"wan_1","task_status":"SUCCEEDED","video_url":"https://oss.example.com/wan.mp4"}}"""))

        val adapter = DashScopeWanxAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.WANX,
            baseUrl = server.url("").toString(),
            apiKey = "sk-dash"
        )
        val sub = adapter.submitTask(cfg, VideoGenerationRequest(shotId = "s4", prompt = "长安夜灯", aspectRatio = "9:16"))
        val submitReq = server.takeRequest()
        assertEquals("enable", submitReq.getHeader("X-DashScope-Async"))
        assertTrue(submitReq.body.readUtf8().contains("720*1280"))

        val res = adapter.pollStatus(cfg, sub)
        assertEquals(RemoteTaskPhase.SUCCEEDED, res.phase)
        assertEquals("https://oss.example.com/wan.mp4", res.videoUrl)
    }

    @Test
    fun `dashscope wanx throws when poll response is missing task_status`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"output":{}}"""))
        val adapter = DashScopeWanxAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.WANX,
            baseUrl = server.url("").toString(),
            apiKey = "sk-dash"
        )
        try {
            adapter.pollStatus(cfg, VideoTaskSubmission(taskId = "wan_empty"))
            fail("Expected AdapterException on missing task_status")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("task_status"))
        }
    }

    @Test
    fun `runway and custom rest adapters parse custom paths accurately`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"rw_7"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"rw_7","status":"SUCCEEDED","output":["https://rw.example.com/7.mp4"]}"""))

        val runway = RunwayVideoAdapter(support)
        val rwCfg = VideoModelConfig(
            providerType = VideoProviderType.RUNWAY,
            baseUrl = server.url("").toString(),
            apiKey = "rw_token"
        )
        val rwSub = runway.submitTask(rwCfg, VideoGenerationRequest(shotId = "s5", prompt = "末世方舟"))
        val rwReq = server.takeRequest()
        assertEquals("2024-11-06", rwReq.getHeader("X-Runway-Version"))
        assertEquals("https://rw.example.com/7.mp4", runway.pollStatus(rwCfg, rwSub).videoUrl)

        // Custom REST
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"job":{"uid":"relay_9"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"job":{"state":"done","result":{"mp4":"https://relay.example.com/9.mp4"}}}"""))

        val custom = CustomRestVideoAdapter(support)
        val cCfg = VideoModelConfig(
            providerType = VideoProviderType.CUSTOM_REST,
            baseUrl = server.url("").toString(),
            apiKey = "relay_key",
            customTemplate = CustomApiTemplate(
                submitPath = "/api/gen",
                pollPathTemplate = "/api/status/{{task_id}}",
                taskIdPath = "job.uid",
                statusPath = "job.state",
                successValues = "done,succeeded",
                videoUrlPath = "job.result.mp4"
            )
        )
        val cSub = custom.submitTask(cCfg, VideoGenerationRequest(shotId = "s6", prompt = "Sora测试"))
        assertEquals("relay_9", cSub.taskId)
        val cPoll = custom.pollStatus(cCfg, cSub)
        assertEquals(RemoteTaskPhase.SUCCEEDED, cPoll.phase)
        assertEquals("https://relay.example.com/9.mp4", cPoll.videoUrl)
    }

    @Test
    fun `dashscope wanx switches t2v model to i2v when firstFrameUrl is provided`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"output":{"task_id":"wan_i2v_1","task_status":"PENDING"}}"""))
        val adapter = DashScopeWanxAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.WANX,
            baseUrl = server.url("").toString(),
            modelName = "wan2.1-t2v-turbo",
            apiKey = "sk-dash"
        )
        adapter.submitTask(
            cfg,
            VideoGenerationRequest(
                shotId = "s7",
                prompt = "图生视频测试",
                firstFrameUrl = "https://img.example.com/frame.png"
            )
        )
        val req = server.takeRequest()
        val body = req.body.readUtf8()
        assertTrue(body.contains("wan2.1-i2v-turbo"))
        assertTrue(body.contains("img_url"))
    }

    @Test
    fun `custom rest adapter does not mark processing task succeeded even if placeholder video url exists`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"processing","video_url":"https://placeholder.example.com/tmp.mp4"}"""))
        val custom = CustomRestVideoAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.CUSTOM_REST,
            baseUrl = server.url("").toString(),
            apiKey = "relay_key"
        )
        val res = custom.pollStatus(cfg, VideoTaskSubmission(taskId = "job_1"))
        assertEquals(RemoteTaskPhase.PROCESSING, res.phase)
    }

    @Test
    fun `custom rest adapter safely ignores non-primitive extraHeadersJson and trims path`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"job_safe"}"""))
        val custom = CustomRestVideoAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.CUSTOM_REST,
            baseUrl = server.url("").toString() + "///",
            apiKey = "relay_key",
            customTemplate = CustomApiTemplate(
                submitPath = "  //v1/custom/submit ",
                extraHeadersJson = """{"X-Valid":"ok","X-Nested":{"a":1},"X-Arr":[1,2]}"""
            )
        )
        val sub = custom.submitTask(cfg, VideoGenerationRequest(shotId = "s8", prompt = "测试"))
        assertEquals("job_safe", sub.taskId)
        val req = server.takeRequest()
        assertEquals("/v1/custom/submit", req.path)
        assertEquals("ok", req.getHeader("X-Valid"))
    }

    private fun customRestConfigWithHeader() = VideoModelConfig(
        providerType = VideoProviderType.CUSTOM_REST,
        baseUrl = server.url("/").toString(),
        apiKey = "test-custom-key",
        customTemplate = CustomApiTemplate(
            submitPath = "/jobs",
            pollPathTemplate = "/jobs/{{task_id}}",
            authHeaderName = "X-Api-Key",
            authValuePrefix = ""
        )
    )

    @Test
    fun `OkHttp never replays a timed out or overloaded model POST internally`() = runTest {
        for (code in listOf(408, 503)) {
            server.enqueue(MockResponse().setResponseCode(code).addHeader("Retry-After", "0"))
        }
        server.enqueue(MockResponse().setBody("{}"))
        for ((index, code) in listOf(408, 503).withIndex()) {
            val result = support.postJson(server.url("/jobs").toString(), "{}")
            assertEquals(code, result.code)
            assertEquals(index + 1, server.requestCount)
        }
    }

    @Test
    fun `custom rest preserves the authenticated POST on a same origin redirect`() = runTest {
        server.enqueue(MockResponse().setResponseCode(307).addHeader("Location", "/redirected-jobs"))
        server.enqueue(MockResponse().setBody("""{"id":"job_redirect"}"""))
        val custom = CustomRestVideoAdapter(support)

        val submitted = custom.submitTask(
            customRestConfigWithHeader(),
            VideoGenerationRequest(shotId = "same_origin", prompt = "A street at dusk")
        )

        assertEquals("job_redirect", submitted.taskId)
        assertEquals(2, server.requestCount)
        val original = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
        val redirected = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
        assertEquals("/jobs", original.path)
        assertEquals("/redirected-jobs", redirected.path)
        assertEquals("POST", redirected.method)
        assertEquals("test-custom-key", redirected.getHeader("X-Api-Key"))
        assertEquals(original.body.readUtf8(), redirected.body.readUtf8())
    }

    @Test
    fun `custom rest declines foreign poll endpoints and redirects before sending a request there`() = runTest {
        MockWebServer().use { foreign ->
            foreign.start()
            val foreignStatusUrl = foreign.url("/status").toString()
            foreign.enqueue(MockResponse().setBody("""{"status":"processing"}"""))
            val custom = CustomRestVideoAdapter(support)
            val config = customRestConfigWithHeader()

            val foreignHint = runCatching {
                custom.pollStatus(config, VideoTaskSubmission(taskId = "job_1", pollEndpointHint = foreignStatusUrl))
            }
            assertTrue(foreignHint.exceptionOrNull() is AdapterException)
            assertEquals(0, server.requestCount)
            assertEquals(0, foreign.requestCount)

            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", foreignStatusUrl))
            val redirect = runCatching { custom.pollStatus(config, VideoTaskSubmission(taskId = "job_1")) }
            assertTrue(redirect.exceptionOrNull() is IOException)
            assertEquals(1, server.requestCount)
            val original = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("/jobs/job_1", original.path)
            assertEquals("test-custom-key", original.getHeader("X-Api-Key"))
            assertEquals(0, foreign.requestCount)
        }
    }

    @Test
    fun `probeEndpoint returns failure result on malformed url without throwing`() = runTest {
        val result = support.probeEndpoint("not-a-valid-url", emptyMap())
        assertFalse(result.success)
        assertEquals(0, result.httpCode)
        assertTrue(result.message.contains("无效的端点配置"))
    }

    @Test
    fun `runway maps over 5s to 10s and falls back to referenceImageUrls when firstFrameUrl is blank`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"rw_ref_1"}"""))
        val runway = RunwayVideoAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.RUNWAY,
            baseUrl = server.url("").toString(),
            apiKey = "rw_token"
        )
        runway.submitTask(
            cfg,
            VideoGenerationRequest(
                shotId = "s_rw_ref",
                prompt = "对话镜头",
                durationSeconds = 6,
                firstFrameUrl = "",
                referenceImageUrls = listOf(
                    "https://cdn.example.com/ref1.png",
                    "https://cdn.example.com/ref2.png"
                )
            )
        )
        val req = server.takeRequest()
        assertEquals("/v1/image_to_video", req.path)
        val body = req.body.readUtf8()
        assertTrue(body.contains("\"duration\":10"))
        assertTrue(body.contains("\"promptImage\":\"https://cdn.example.com/ref1.png\""))
        assertTrue(body.contains("referenceImages"))
        assertTrue(body.contains("https://cdn.example.com/ref2.png"))
    }

    @Test
    fun `wanx, hailuo, and custom rest forward referenceImageUrls and fall back when firstFrameUrl is blank`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"output":{"task_id":"wan_ref_1","task_status":"PENDING"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"base_resp":{"status_code":0},"task_id":"hl_ref_1"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"cr_ref_1"}"""))

        val refs = listOf("https://cdn.example.com/c1.png", "https://cdn.example.com/c2.png")

        // Wanx
        val wanx = DashScopeWanxAdapter(support)
        wanx.submitTask(
            VideoModelConfig(
                providerType = VideoProviderType.WANX,
                baseUrl = server.url("").toString(),
                modelName = "wan2.1-t2v-turbo",
                apiKey = "sk-dash"
            ),
            VideoGenerationRequest(shotId = "s_w", prompt = "万相参考", referenceImageUrls = refs)
        )
        val wanxBody = server.takeRequest().body.readUtf8()
        assertTrue(wanxBody.contains("wan2.1-i2v-turbo"))
        assertTrue(wanxBody.contains("\"img_url\":\"https://cdn.example.com/c1.png\""))
        assertTrue(wanxBody.contains("reference_image_urls"))
        assertTrue(wanxBody.contains("https://cdn.example.com/c2.png"))

        // Hailuo (S2V fallback when firstFrameUrl is blank: emits subject_reference without colliding first_frame_image, clamps 10s to 768P)
        val hailuo = MiniMaxHailuoAdapter(support)
        hailuo.submitTask(
            VideoModelConfig(
                providerType = VideoProviderType.HAILUO,
                baseUrl = server.url("").toString(),
                apiKey = "hl_key",
                defaultResolution = "1080p"
            ),
            VideoGenerationRequest(shotId = "s_h", prompt = "海螺参考", durationSeconds = 7, referenceImageUrls = refs)
        )
        val hailuoBody = server.takeRequest().body.readUtf8()
        assertFalse(hailuoBody.contains("first_frame_image"))
        assertTrue(hailuoBody.contains("subject_reference"))
        assertTrue(hailuoBody.contains("https://cdn.example.com/c1.png"))
        assertTrue(hailuoBody.contains("\"duration\":10"))
        assertTrue(hailuoBody.contains("\"resolution\":\"768P\""))

        // Custom REST
        val custom = CustomRestVideoAdapter(support)
        custom.submitTask(
            VideoModelConfig(
                providerType = VideoProviderType.CUSTOM_REST,
                baseUrl = server.url("").toString(),
                apiKey = "cr_key"
            ),
            VideoGenerationRequest(shotId = "s_c", prompt = "自定义参考", referenceImageUrls = refs)
        )
        val customBody = server.takeRequest().body.readUtf8()
        assertTrue(customBody.contains("\"image_url\":\"https://cdn.example.com/c1.png\""))
        assertTrue(customBody.contains("reference_image_urls"))
        assertTrue(customBody.contains("https://cdn.example.com/c2.png"))
    }

    @Test
    fun `wave16 hardening validates runway ratios, wanx discrete duration, custom rest raw json array, and blocks local paths`() = runTest {
        // 1. Runway official ratios never emit 1920:1080 and default unknown to 1280:720
        val runway = RunwayVideoAdapter(support)
        assertEquals("1280:720", runway.resolveRatio("1080p", "16:9"))
        assertEquals("720:1280", runway.resolveRatio("1080p", "9:16"))
        assertEquals("1584:672", runway.resolveRatio("1080p", "21:9"))
        assertEquals("1280:720", runway.resolveRatio("1080p", ""))

        // 2. DashScope Wanx defaults unknown ratio to 16:9 and clamps duration to 5 or 10, stripping local paths
        val wanx = DashScopeWanxAdapter(support)
        assertEquals("1280*720", wanx.resolveSize("720p", ""))
        assertEquals("1920*1080", wanx.resolveSize("1080p", "unknown"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"output":{"task_id":"wan_w16","task_status":"PENDING"}}"""))
        wanx.submitTask(
            VideoModelConfig(
                providerType = VideoProviderType.WANX,
                baseUrl = server.url("").toString(),
                apiKey = "sk-dash"
            ),
            VideoGenerationRequest(
                shotId = "s_w16",
                prompt = "测试",
                aspectRatio = "",
                durationSeconds = 7,
                firstFrameUrl = "/data/user/0/com.huangguo.drama/files/kf.png",
                referenceImageUrls = listOf("/data/user/0/local.png", "https://cdn.example.com/ok.png")
            )
        )
        val wanxReqBody = server.takeRequest().body.readUtf8()
        assertFalse(wanxReqBody.contains("/data/user/0/"))
        assertTrue(wanxReqBody.contains("\"size\":\"1280*720\""))
        assertTrue(wanxReqBody.contains("\"duration\":10"))

        // 3. CustomRestVideoAdapter inserts {{reference_image_urls}} as raw JSON array, never escaped string
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"cr_raw_arr"}"""))
        val custom = CustomRestVideoAdapter(support)
        custom.submitTask(
            VideoModelConfig(
                providerType = VideoProviderType.CUSTOM_REST,
                baseUrl = server.url("").toString(),
                apiKey = "cr_key",
                customTemplate = CustomApiTemplate(
                    requestBodyTemplate = """{"model":"{{model}}","prompt":"{{prompt}}","reference_image_urls":{{reference_image_urls}}}"""
                )
            ),
            VideoGenerationRequest(
                shotId = "s_cr_arr",
                prompt = "raw array test",
                referenceImageUrls = listOf("/data/user/0/bad.png", "https://cdn.example.com/r1.png", "https://cdn.example.com/r2.png")
            )
        )
        val customReqBody = server.takeRequest().body.readUtf8()
        assertFalse(customReqBody.contains("/data/user/0/bad.png"))
        assertFalse(customReqBody.contains("\\\"https://"))
        assertTrue(customReqBody.contains("\"reference_image_urls\":[\"https://cdn.example.com/r1.png\",\"https://cdn.example.com/r2.png\"]"))
    }
}
