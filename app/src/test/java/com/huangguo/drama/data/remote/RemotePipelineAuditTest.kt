package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.CustomApiTemplate
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskSubmission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory

class RemotePipelineAuditTest {

    private lateinit var server: MockWebServer
    private lateinit var httpClient: OkHttpClient
    private lateinit var support: HttpAdapterSupport
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        httpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        support = HttpAdapterSupport(httpClient)
        tempDir = createTempDirectory("remote_pipeline_audit").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    private fun sampleShot(
        id: String = "shot_1",
        shotIndex: Int = 1,
        dialogue: String = "台词测试",
        scale: ShotScale = ShotScale.CU,
        localAudioPath: String = "",
        keyframeLocalPath: String = "",
        localVideoPath: String = ""
    ): StoryboardShot = StoryboardShot(
        id = id,
        episodeId = "ep_audit",
        projectId = "proj_audit",
        shotIndex = shotIndex,
        scale = scale,
        visualPrompt = "竖屏电影级写实镜头",
        dialogue = dialogue,
        localAudioPath = localAudioPath,
        keyframeLocalPath = keyframeLocalPath,
        localVideoPath = localVideoPath
    )

    // ==================== AutoEpisodeDirector 边界与取消传播审计 ====================

    @Test
    fun `director handles failed and empty retry without NPE and skips assembly`() = runTest {
        val director = AutoEpisodeDirector()
        val shot1 = sampleShot(id = "s1", shotIndex = 1)
        val shot2 = sampleShot(id = "s2", shotIndex = 2)
        val videoAttempts = mutableListOf<Pair<String, Boolean>>()
        var assembleCalled = false

        val summary = director.produceEpisodeEndToEnd(
            shots = listOf(shot1, shot2),
            generateAudio = { id -> Result.success(sampleShot(id = id, localAudioPath = "/mock/$id.wav")) },
            generateKeyframe = { id -> Result.success(sampleShot(id = id, keyframeLocalPath = "/mock/$id.png")) },
            extractPrevTailFrame = { Result.failure(IllegalStateException("no prev video")) },
            generateVideo = { shotId, forceNewSubmit ->
                videoAttempts.add(shotId to forceNewSubmit)
                when {
                    shotId == "s1" && !forceNewSubmit -> Result.failure(RuntimeException("first failed"))
                    shotId == "s1" && forceNewSubmit -> Result.failure(RuntimeException("retry failed"))
                    shotId == "s2" && !forceNewSubmit -> Result.success(sampleShot(id = "s2", localVideoPath = ""))
                    else -> Result.success(sampleShot(id = "s2", localVideoPath = "   "))
                }
            },
            assembleEpisode = {
                assembleCalled = true
                Result.success("/mock/should_not_exist.mp4")
            },
            isVideoValid = { it.isNotBlank() && it.endsWith(".mp4") }
        )

        assertEquals(
            listOf("s1" to false, "s1" to true, "s2" to false, "s2" to true),
            videoAttempts
        )
        assertFalse(assembleCalled)
        assertEquals(2, summary.totalShots)
        assertEquals(0, summary.videosSucceeded)
        assertEquals(2, summary.videosFailed)
        assertNull(summary.exportedVideoPath)
    }

    @Test
    fun `director propagates CancellationException immediately across all stages`() = runTest {
        val director = AutoEpisodeDirector()
        val validAudio = File(tempDir, "valid_audio.wav").apply { writeBytes(ByteArray(64) { 1 }) }
        val validVideo = File(tempDir, "valid_video.mp4").apply { writeBytes(ByteArray(64) { 2 }) }

        // 1) Cancellation inside generateAudio (thrown directly)
        try {
            director.produceEpisodeEndToEnd(
                shots = listOf(sampleShot(id = "c_audio")),
                generateAudio = { throw CancellationException("cancel in audio") },
                generateKeyframe = { fail("should not reach keyframe"); Result.failure(AssertionError()) },
                extractPrevTailFrame = { Result.failure(AssertionError()) },
                generateVideo = { _, _ -> Result.failure(AssertionError()) },
                assembleEpisode = { Result.failure(AssertionError()) }
            )
            fail("Expected CancellationException from generateAudio")
        } catch (ce: CancellationException) {
            assertEquals("cancel in audio", ce.message)
        }

        // 2) Cancellation wrapped inside Result.failure in generateVideo retry
        try {
            director.produceEpisodeEndToEnd(
                shots = listOf(sampleShot(id = "c_retry", dialogue = "")),
                generateAudio = { Result.success(sampleShot(id = "c_retry", dialogue = "")) },
                generateKeyframe = { Result.success(sampleShot(id = "c_retry", dialogue = "", keyframeLocalPath = "/k.png")) },
                extractPrevTailFrame = { Result.failure(IllegalStateException("unused")) },
                generateVideo = { _, forceNewSubmit ->
                    if (!forceNewSubmit) {
                        Result.failure(RuntimeException("initial QC fail"))
                    } else {
                        Result.failure(CancellationException("cancel in retry"))
                    }
                },
                assembleEpisode = { Result.failure(AssertionError()) },
                isVideoValid = { false }
            )
            fail("Expected CancellationException from generateVideo retry")
        } catch (ce: CancellationException) {
            assertEquals("cancel in retry", ce.message)
        }

        // 3) Cancellation inside updateShotDuration hook
        try {
            director.produceEpisodeEndToEnd(
                shots = listOf(sampleShot(id = "c_dur").copy(audioDurationMs = 8000L, durationSeconds = 5)),
                generateAudio = { Result.success(sampleShot(id = "c_dur").copy(localAudioPath = validAudio.absolutePath, audioDurationMs = 8000L, durationSeconds = 5)) },
                generateKeyframe = { fail("should not reach keyframe"); Result.failure(AssertionError()) },
                extractPrevTailFrame = { Result.failure(AssertionError()) },
                generateVideo = { _, _ -> Result.failure(AssertionError()) },
                assembleEpisode = { Result.failure(AssertionError()) },
                updateShotDuration = { _, _ -> throw CancellationException("cancel in duration") }
            )
            fail("Expected CancellationException from updateShotDuration")
        } catch (ce: CancellationException) {
            assertEquals("cancel in duration", ce.message)
        }

        // 4) Cancellation inside applyLipSync
        try {
            director.produceEpisodeEndToEnd(
                shots = listOf(
                    sampleShot(
                        id = "c_lip",
                        dialogue = "口型取消测试",
                        scale = ShotScale.CU,
                        localAudioPath = validAudio.absolutePath,
                        localVideoPath = validVideo.absolutePath
                    )
                ),
                generateAudio = { Result.success(sampleShot(id = "c_lip")) },
                generateKeyframe = { Result.success(sampleShot(id = "c_lip", keyframeLocalPath = "/k.png")) },
                extractPrevTailFrame = { Result.failure(IllegalStateException("unused")) },
                generateVideo = { _, _ -> Result.success(sampleShot(id = "c_lip", localVideoPath = validVideo.absolutePath)) },
                assembleEpisode = { fail("should not reach assemble"); Result.failure(AssertionError()) },
                enableAutoLipSync = true,
                applyLipSync = { throw CancellationException("cancel in lipsync") }
            )
            fail("Expected CancellationException from applyLipSync")
        } catch (ce: CancellationException) {
            assertEquals("cancel in lipsync", ce.message)
        }

        // 5) Cancellation inside produceMultipleEpisodesEndToEnd
        try {
            director.produceMultipleEpisodesEndToEnd(
                episodeIds = listOf("ep_1", "ep_2"),
                loadShots = { epId ->
                    if (epId == "ep_1") throw CancellationException("cancel in batch")
                    emptyList()
                },
                generateAudio = { Result.failure(AssertionError()) },
                generateKeyframe = { Result.failure(AssertionError()) },
                extractPrevTailFrame = { Result.failure(AssertionError()) },
                generateVideo = { Result.failure(AssertionError()) },
                assembleEpisode = { _, _, _, _ -> Result.failure(AssertionError()) }
            )
            fail("Expected CancellationException from produceMultipleEpisodesEndToEnd")
        } catch (ce: CancellationException) {
            assertEquals("cancel in batch", ce.message)
        }
    }

    // ==================== CloudTtsService 边界与取消安全审计 ====================

    @Test
    fun `cloud tts handles HTTP 500, empty body, and JSON error body without leaking temp files`() = runTest {
        val service = CloudTtsService(httpClient, tempDir)
        val openAiCfg = TtsModelConfig(
            providerType = TtsProviderType.OPENAI_COMPAT_TTS,
            baseUrl = server.url("/v1").toString(),
            apiKey = "sk-test"
        )

        // HTTP 500
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"message":"tts server crash"}}"""))
        try {
            service.synthesizeDialogue(openAiCfg, "测试五百错误", "alloy", "tts_500")
            fail("Expected AdapterException on HTTP 500")
        } catch (e: AdapterException) {
            assertEquals(500, e.httpCode)
            assertFalse(File(tempDir, "tts_500.mp3").exists())
            assertFalse(File(tempDir, "tts_500.mp3.tmp").exists())
        }

        // HTTP 200 with empty body
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        try {
            service.synthesizeDialogue(openAiCfg, "测试空响应体", "alloy", "tts_empty")
            fail("Expected AdapterException on empty body")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("空"))
            assertFalse(File(tempDir, "tts_empty.mp3").exists())
            assertFalse(File(tempDir, "tts_empty.mp3.tmp").exists())
        }

        // HTTP 200 with JSON error payload instead of audio stream
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"error":"quota exceeded"}""")
        )
        try {
            service.synthesizeDialogue(openAiCfg, "测试伪200错误", "alloy", "tts_json_err")
            fail("Expected AdapterException when TTS returns JSON content-type")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("JSON"))
            assertFalse(File(tempDir, "tts_json_err.mp3").exists())
            assertFalse(File(tempDir, "tts_json_err.mp3.tmp").exists())
        }

        // CosyVoice truncated JSON
        val cosyCfg = TtsModelConfig(
            providerType = TtsProviderType.DASHSCOPE_COSYVOICE,
            baseUrl = server.url("/api/v1").toString(),
            apiKey = "sk-cosy"
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"output":{"audio":{"url":"https://truncated""")
        )
        try {
            service.synthesizeDialogue(cosyCfg, "测试截断JSON", "longxiaochun", "cosy_trunc")
            fail("Expected AdapterException on truncated CosyVoice JSON")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("JSON"))
            assertFalse(File(tempDir, "cosy_trunc.mp3").exists())
            assertFalse(File(tempDir, "cosy_trunc.mp3.tmp").exists())
        }
    }

    @Test
    fun `cloud tts propagates CancellationException on cancelled in-flight request`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeadersDelay(5, TimeUnit.SECONDS)
                .addHeader("Content-Type", "audio/mpeg")
                .setBody("FAKE_AUDIO_BYTES")
        )

        val service = CloudTtsService(httpClient, tempDir)
        val cfg = TtsModelConfig(
            providerType = TtsProviderType.OPENAI_COMPAT_TTS,
            baseUrl = server.url("/v1").toString(),
            apiKey = "sk-cancel"
        )

        val job = async {
            service.synthesizeDialogue(cfg, "取消配音测试", "alloy", "tts_cancel")
        }
        delay(80)
        job.cancel()
        try {
            job.await()
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            assertFalse(File(tempDir, "tts_cancel.mp3").exists())
            assertFalse(File(tempDir, "tts_cancel.mp3.tmp").exists())
        }
    }

    // ==================== LipSyncService 边界与取消安全审计 ====================

    @Test
    fun `lip sync handles HTTP 500, empty body, and truncated JSON with clear AdapterException`() = runTest {
        val service = LipSyncService(support, tempDir)
        val klingCfg = LipSyncModelConfig(
            providerType = LipSyncProviderType.KLING_LIPSYNC,
            baseUrl = server.url("").toString(),
            apiKey = "kling_key"
        )

        // HTTP 500
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"message":"upstream 500"}"""))
        try {
            service.applyLipSync(
                config = klingCfg,
                videoUrl = "https://cdn.example.com/v.mp4",
                audioUrl = "https://cdn.example.com/a.mp3",
                shotId = "ls_500",
                pollIntervalMs = 10L,
                maxAttempts = 2
            )
            fail("Expected AdapterException on HTTP 500")
        } catch (e: AdapterException) {
            assertEquals(500, e.httpCode)
        }

        // HTTP 200 empty body
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        try {
            service.applyLipSync(
                config = klingCfg,
                videoUrl = "https://cdn.example.com/v.mp4",
                audioUrl = "https://cdn.example.com/a.mp3",
                shotId = "ls_empty",
                pollIntervalMs = 10L,
                maxAttempts = 2
            )
            fail("Expected AdapterException on empty body")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("空响应") || e.message.contains("JSON"))
        }

        // MuseTalk truncated JSON
        val museCfg = LipSyncModelConfig(
            providerType = LipSyncProviderType.MUSETALK_COMPAT,
            baseUrl = server.url("").toString(),
            apiKey = "muse_key"
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"task_id":"m1","status": """))
        try {
            service.applyLipSync(
                config = museCfg,
                videoUrl = "https://cdn.example.com/v.mp4",
                audioUrl = "https://cdn.example.com/a.mp3",
                shotId = "ls_trunc",
                pollIntervalMs = 10L,
                maxAttempts = 2
            )
            fail("Expected AdapterException on truncated JSON")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("JSON"))
        }

        // fal.ai LatentSync HTTP 200 empty body
        val falCfg = LipSyncModelConfig(
            providerType = LipSyncProviderType.FAL_LATENTSYNC,
            baseUrl = server.url("").toString(),
            apiKey = "fal_key"
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html>bad gateway</html>"))
        try {
            service.applyLipSync(
                config = falCfg,
                videoUrl = "https://cdn.example.com/v.mp4",
                audioUrl = "https://cdn.example.com/a.mp3",
                shotId = "ls_html",
                pollIntervalMs = 10L,
                maxAttempts = 2
            )
            fail("Expected AdapterException on HTML response")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("JSON"))
        }
    }

    @Test
    fun `lip sync propagates CancellationException during polling without leaving temp files`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"task_id":"muse_slow_1"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"processing"}"""))

        val service = LipSyncService(support, tempDir)
        val cfg = LipSyncModelConfig(
            providerType = LipSyncProviderType.MUSETALK_COMPAT,
            baseUrl = server.url("").toString(),
            apiKey = "muse_key"
        )

        val job = async {
            service.applyLipSync(
                config = cfg,
                videoUrl = "https://cdn.example.com/v.mp4",
                audioUrl = "https://cdn.example.com/a.mp3",
                shotId = "ls_cancel",
                pollIntervalMs = 5_000L,
                maxAttempts = 5
            )
        }
        delay(80)
        job.cancel()
        try {
            job.await()
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            assertTrue(tempDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
        }
    }

    // ==================== 6 大视频模型适配器边界/容错审计 ====================

    @Test
    fun `kling adapter throws diagnostic AdapterException on truncated JSON, missing task_id, and empty succeeded url`() = runTest {
        val adapter = KlingVideoAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.KLING,
            baseUrl = server.url("").toString(),
            apiKey = "ak_kling",
            secondaryKey = "sk_kling"
        )
        val req = VideoGenerationRequest(shotId = "k1", prompt = "暴雨古巷")

        // Truncated JSON on submit
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"code":0,"data":{"task_id":"trun"""))
        try {
            adapter.submitTask(cfg, req)
            fail("Expected AdapterException on truncated JSON")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("JSON"))
        }

        // Missing task_id on submit
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"code":0,"data":{}}"""))
        try {
            adapter.submitTask(cfg, req)
            fail("Expected AdapterException on missing task_id")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("task_id"))
        }

        // Succeeded poll with empty videoUrl
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"code":0,"data":{"task_id":"k_1","task_status":"succeed","task_result":{"videos":[]}}}"""
            )
        )
        try {
            adapter.pollStatus(cfg, VideoTaskSubmission(taskId = "k_1"))
            fail("Expected AdapterException on empty video url when succeeded")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("未返回视频下载地址"))
        }
    }

    @Test
    fun `seedance adapter throws diagnostic AdapterException on empty body, non-JSON, HTTP 502, and empty succeeded url`() = runTest {
        val adapter = VolcengineSeedanceAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.SEEDANCE,
            baseUrl = server.url("/api/v3").toString(),
            apiKey = "volc_key"
        )
        val req = VideoGenerationRequest(shotId = "sd1", prompt = "霓虹天台")

        // Empty body on submit
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        try {
            adapter.submitTask(cfg, req)
            fail("Expected AdapterException on empty body")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("JSON"))
        }

        // HTTP 502 HTML error
        server.enqueue(MockResponse().setResponseCode(502).setBody("<html>502 Bad Gateway</html>"))
        try {
            adapter.submitTask(cfg, req)
            fail("Expected AdapterException on HTTP 502")
        } catch (e: AdapterException) {
            assertEquals(502, e.httpCode)
        }

        // Non-JSON on poll
        server.enqueue(MockResponse().setResponseCode(200).setBody("not-json-at-all"))
        try {
            adapter.pollStatus(cfg, VideoTaskSubmission(taskId = "sd_1"))
            fail("Expected AdapterException on non-JSON poll")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("JSON"))
        }

        // Succeeded poll with empty video_url
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"sd_1","status":"succeeded","content":{}}"""))
        try {
            adapter.pollStatus(cfg, VideoTaskSubmission(taskId = "sd_1"))
            fail("Expected AdapterException on empty video url")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("未返回视频下载地址"))
        }
    }

    @Test
    fun `custom rest adapter throws AdapterException on truncated JSON, empty poll object, and succeeded without url`() = runTest {
        val adapter = CustomRestVideoAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.CUSTOM_REST,
            baseUrl = server.url("").toString(),
            apiKey = "custom_key",
            customTemplate = CustomApiTemplate()
        )
        val req = VideoGenerationRequest(shotId = "cr1", prompt = "赛博雨夜")

        // Truncated JSON on submit
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"abc"""))
        try {
            adapter.submitTask(cfg, req)
            fail("Expected AdapterException on truncated JSON")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("JSON"))
        }

        // Empty JSON object on poll MUST throw AdapterException instead of looping as PROCESSING
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{}"""))
        try {
            adapter.pollStatus(cfg, VideoTaskSubmission(taskId = "cr_1"))
            fail("Expected AdapterException when both status and videoUrl are missing")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("status"))
        }

        // Non-JSON HTML on poll MUST throw AdapterException instead of looping as PROCESSING
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html>proxy error</html>"))
        try {
            adapter.pollStatus(cfg, VideoTaskSubmission(taskId = "cr_1"))
            fail("Expected AdapterException on HTML poll body")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("JSON"))
        }

        // Succeeded status without video_url
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"succeeded"}"""))
        try {
            adapter.pollStatus(cfg, VideoTaskSubmission(taskId = "cr_1"))
            fail("Expected AdapterException on succeeded without videoUrl")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("未返回视频下载地址"))
        }
    }

    @Test
    fun `wanx, hailuo, and runway adapters throw diagnostic AdapterException on malformed JSON and empty succeeded url`() = runTest {
        val req = VideoGenerationRequest(shotId = "w1", prompt = "长安雪夜")

        // DashScope Wanx
        val wanx = DashScopeWanxAdapter(support)
        val wanxCfg = VideoModelConfig(
            providerType = VideoProviderType.WANX,
            baseUrl = server.url("").toString(),
            apiKey = "sk-wanx"
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("{bad"))
        try {
            wanx.submitTask(wanxCfg, req)
            fail("Expected AdapterException on malformed Wanx submit JSON")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("JSON"))
        }
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"output":{"task_status":"SUCCEEDED"}}"""))
        try {
            wanx.pollStatus(wanxCfg, VideoTaskSubmission(taskId = "w_1"))
            fail("Expected AdapterException on Wanx succeeded without video_url")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("未返回视频下载地址"))
        }

        // MiniMax Hailuo
        val hailuo = MiniMaxHailuoAdapter(support)
        val hailuoCfg = VideoModelConfig(
            providerType = VideoProviderType.HAILUO,
            baseUrl = server.url("").toString(),
            apiKey = "mm-key"
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        try {
            hailuo.submitTask(hailuoCfg, req)
            fail("Expected AdapterException on empty Hailuo submit body")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("JSON"))
        }
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"task_id":"h_1","status":"Success"}"""))
        try {
            hailuo.pollStatus(hailuoCfg, VideoTaskSubmission(taskId = "h_1"))
            fail("Expected AdapterException on Hailuo succeeded without video_url or file_id")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("未返回视频下载地址"))
        }

        // Runway
        val runway = RunwayVideoAdapter(support)
        val runwayCfg = VideoModelConfig(
            providerType = VideoProviderType.RUNWAY,
            baseUrl = server.url("").toString(),
            apiKey = "rw-key"
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("truncated{"))
        try {
            runway.submitTask(runwayCfg, req)
            fail("Expected AdapterException on truncated Runway submit JSON")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("JSON"))
        }
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"rw_1","status":"SUCCEEDED","output":[]}"""))
        try {
            runway.pollStatus(runwayCfg, VideoTaskSubmission(taskId = "rw_1"))
            fail("Expected AdapterException on Runway succeeded without output url")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("未返回视频下载地址"))
        }
    }
}
