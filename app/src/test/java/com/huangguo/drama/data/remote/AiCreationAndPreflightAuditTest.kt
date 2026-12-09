package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.DramaPacingDoctor
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory

class AiCreationAndPreflightAuditTest {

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
        tempDir = createTempDirectory("ai_creation_preflight_audit").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    private fun sampleProject(
        id: String = "proj_audit",
        title: String = "暴雨逆袭",
        genre: DramaGenre = DramaGenre.DOMINEERING_CEO
    ): DramaProject = DramaProject(
        id = id,
        title = title,
        genre = genre,
        logline = "雨夜归来强势反转",
        visualStyle = "电影级写实质感，高对比冷青暖金",
        aspectRatio = "9:16"
    )

    private fun sampleEpisode(
        id: String = "ep_audit_1",
        episodeNumber: Int = 1,
        title: String = "第1集：雨夜亮牌",
        synopsis: String = "主角在宴会厅反杀对手",
        hookEnding: String = "神秘来电揭开真正幕后黑手"
    ): Episode = Episode(
        id = id,
        projectId = "proj_audit",
        episodeNumber = episodeNumber,
        title = title,
        synopsis = synopsis,
        hookEnding = hookEnding
    )

    private fun sampleShot(
        id: String = "shot_audit_1",
        shotIndex: Int = 1,
        scale: ShotScale = ShotScale.WS,
        cameraMovement: CameraMovement = CameraMovement.FIXED,
        visualPrompt: String = "宴会大厅全景站立",
        dialogue: String = "今天我们慢慢讨论一下后续安排吧",
        emotionMood: String = "平静",
        sfxCue: String = "",
        transitionType: String = "cut"
    ): StoryboardShot = StoryboardShot(
        id = id,
        episodeId = "ep_audit_1",
        projectId = "proj_audit",
        shotIndex = shotIndex,
        scale = scale,
        cameraMovement = cameraMovement,
        visualPrompt = visualPrompt,
        dialogue = dialogue,
        emotionMood = emotionMood,
        sfxCue = sfxCue,
        transitionType = transitionType
    )

    private fun assertNoTmpFilesLeaked(dir: File) {
        val leaked = dir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue("Expected no .tmp files leaked, found: $leaked", leaked.isEmpty())
    }

    // ==================== ImageGenerationService 容错、取消与无 .tmp 泄漏 ====================

    @Test
    fun `image generation handles HTTP 500, non-JSON plain text, and download failure without leaking tmp files`() = runTest {
        val service = ImageGenerationService(support, tempDir)
        val config = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = server.url("/v1").toString(),
            modelName = "seedream-3",
            apiKey = "sk-img-test"
        )

        // 1) HTTP 500
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"message":"image backend error"}}"""))
        try {
            service.generateKeyframe(config, "雨夜特写", "镜1", "img_500")
            fail("Expected AdapterException on HTTP 500")
        } catch (e: AdapterException) {
            assertEquals(500, e.httpCode)
            assertFalse(File(tempDir, "img_500.png").exists())
            assertNoTmpFilesLeaked(tempDir)
        }

        // 2) HTTP 200 with non-JSON plain text body
        server.enqueue(MockResponse().setResponseCode(200).setBody("OK plain text response"))
        try {
            service.generateKeyframe(config, "雨夜特写", "镜2", "img_plain")
            fail("Expected AdapterException on non-JSON response")
        } catch (e: AdapterException) {
            assertEquals(200, e.httpCode)
            assertTrue(e.message.contains("非 JSON"))
            assertFalse(File(tempDir, "img_plain.png").exists())
            assertNoTmpFilesLeaked(tempDir)
        }

        // 3) HTTP 200 with valid JSON pointing to invalid download URL
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"url":"not-a-valid-url"}]}"""))
        try {
            service.generateKeyframe(config, "雨夜特写", "镜3", "img_bad_url")
            fail("Expected AdapterException on invalid download URL")
        } catch (e: AdapterException) {
            assertFalse(File(tempDir, "img_bad_url.png").exists())
            assertNoTmpFilesLeaked(tempDir)
        }

        // 4) HTTP 200 JSON + download returns empty body
        val emptyDownloadUrl = server.url("/cdn/empty.png").toString()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"url":"$emptyDownloadUrl"}]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        try {
            service.generateKeyframe(config, "雨夜特写", "镜4", "img_empty_dl")
            fail("Expected AdapterException on empty image download body")
        } catch (e: AdapterException) {
            assertFalse(File(tempDir, "img_empty_dl.png").exists())
            assertNoTmpFilesLeaked(tempDir)
        }
    }

    @Test
    fun `dashscope wanx rejects non-JSON submit and poll responses cleanly`() = runTest {
        val service = ImageGenerationService(support, tempDir)
        val config = ImageModelConfig(
            providerType = ImageProviderType.DASHSCOPE_WANX_IMG,
            baseUrl = server.url("").toString(),
            modelName = "wanx2.1-t2i-turbo",
            apiKey = "sk-wanx-test"
        )

        server.enqueue(MockResponse().setResponseCode(200).setBody("<html>bad gateway</html>"))
        try {
            service.generateKeyframe(config, "古风雨夜", "镜1", "wanx_non_json")
            fail("Expected AdapterException on non-JSON submit response")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("非 JSON"))
            assertNoTmpFilesLeaked(tempDir)
        }
    }

    @Test
    fun `image host uploader rejects empty response, HTTP 500, non-JSON, and invalid URLs across all modes`() = runTest {
        val uploader = ImageHostUploader(httpClient)
        val sampleFile = File(tempDir, "upload_test.png").apply {
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x01, 0x02))
        }

        // 1) LITTERBOX_FREE: empty response
        server.enqueue(MockResponse().setResponseCode(200).setBody("   "))
        try {
            uploader.uploadImage(
                ImageHostConfig(mode = ImageHostMode.LITTERBOX_FREE, uploadUrl = server.url("/litterbox").toString()),
                sampleFile
            )
            fail("Expected AdapterException on empty litterbox response")
        } catch (e: AdapterException) {
            assertEquals(200, e.httpCode)
        }

        // 2) LITTERBOX_FREE: invalid URL ("https://" without host)
        server.enqueue(MockResponse().setResponseCode(200).setBody("https://"))
        try {
            uploader.uploadImage(
                ImageHostConfig(mode = ImageHostMode.LITTERBOX_FREE, uploadUrl = server.url("/litterbox").toString()),
                sampleFile
            )
            fail("Expected AdapterException on invalid litterbox URL")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("非法 URL"))
        }

        // 3) LITTERBOX_FREE: HTTP 500
        server.enqueue(MockResponse().setResponseCode(500).setBody("server failure"))
        try {
            uploader.uploadImage(
                ImageHostConfig(mode = ImageHostMode.LITTERBOX_FREE, uploadUrl = server.url("/litterbox").toString()),
                sampleFile
            )
            fail("Expected AdapterException on litterbox HTTP 500")
        } catch (e: AdapterException) {
            assertEquals(500, e.httpCode)
        }

        // 4) PRESIGNED_PUT: invalid publicUrlOverride rejected before network call
        try {
            uploader.uploadImage(
                ImageHostConfig(
                    mode = ImageHostMode.PRESIGNED_PUT,
                    uploadUrl = server.url("/presigned?sig=1").toString(),
                    publicUrlOverride = "not-a-valid-url"
                ),
                sampleFile
            )
            fail("Expected AdapterException on invalid publicUrlOverride")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("覆盖项无效"))
        }

        // 5) CUSTOM_MULTIPART: empty response & non-JSON response & invalid extracted URL
        val customConfig = ImageHostConfig(
            mode = ImageHostMode.CUSTOM_MULTIPART,
            uploadUrl = server.url("/custom/upload").toString(),
            responseUrlJsonPath = "data.url"
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        try {
            uploader.uploadImage(customConfig, sampleFile)
            fail("Expected AdapterException on empty custom multipart response")
        } catch (e: AdapterException) {
            assertEquals(200, e.httpCode)
        }

        server.enqueue(MockResponse().setResponseCode(200).setBody("plain text ok"))
        try {
            uploader.uploadImage(customConfig, sampleFile)
            fail("Expected AdapterException on non-JSON custom multipart response")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("非 JSON"))
        }

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":{"url":"ftp://invalid.host/a.png"}}"""))
        try {
            uploader.uploadImage(customConfig, sampleFile)
            fail("Expected AdapterException on non-http URL in custom multipart JSON")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("非法"))
        }
    }

    @Test
    fun `image generation and upload propagate CancellationException and leave no tmp files`() = runBlocking {
        val service = ImageGenerationService(support, tempDir)
        val config = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = server.url("/v1").toString(),
            modelName = "seedream-3",
            apiKey = "sk-cancel-img"
        )

        val slowImageUrl = server.url("/cdn/slow.png").toString()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"url":"$slowImageUrl"}]}"""))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeadersDelay(5, TimeUnit.SECONDS)
                .setBody("delayed-bytes")
        )

        val job = async(Dispatchers.IO) {
            service.generateKeyframe(config, "取消测试", "镜1", "cancel_img")
        }
        delay(200)
        job.cancel(CancellationException("user cancelled image gen"))
        try {
            job.await()
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }
        assertFalse(File(tempDir, "cancel_img.png").exists())
        assertNoTmpFilesLeaked(tempDir)
    }

    // ==================== LlmScriptGenerator 容错、拆集、续写与取消传播 ====================

    @Test
    fun `llm script generator falls back cleanly on truncated JSON and plain text responses`() = runTest {
        val generator = LlmScriptGenerator(support)
        val llmConfig = LlmModelConfig(
            baseUrl = server.url("/v1").toString(),
            modelName = "deepseek-chat",
            apiKey = "sk-llm-audit"
        )

        // 1) Truncated JSON inside choices[0].message.content
        val truncatedPayload = """{"episodes":[{"episodeNumber":1,"title":"第1集","shots":[{"scale":"CU","visualPrompt":"雨夜"""
        val truncatedResp = """{"choices":[{"message":{"content":${JsonPrimitive(truncatedPayload)}}}]}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(truncatedResp))

        val out1 = generator.generateEpisodesAndShots(
            projectId = "p_trunc",
            title = "断章测试",
            genre = DramaGenre.GOD_OF_WAR,
            premise = "战神归来亮牌",
            characters = emptyList(),
            episodeCount = 1,
            shotsPerEpisode = 4,
            defaultProviderId = "local_demo",
            llmConfig = llmConfig
        )
        assertFalse(out1.usedRemoteLlm)
        assertEquals(1, out1.episodes.size)
        assertEquals(4, out1.shots.size)

        // 2) Non-JSON plain text HTTP 200 response
        server.enqueue(MockResponse().setResponseCode(200).setBody("Service temporarily busy"))
        val out2 = generator.generateEpisodesAndShots(
            projectId = "p_plain",
            title = "纯文本容错",
            genre = DramaGenre.DOMINEERING_CEO,
            premise = "",
            characters = emptyList(),
            episodeCount = 1,
            shotsPerEpisode = 3,
            defaultProviderId = "local_demo",
            llmConfig = llmConfig
        )
        assertFalse(out2.usedRemoteLlm)
        assertEquals(1, out2.episodes.size)
        assertEquals(3, out2.shots.size)
    }

    @Test
    fun `llm script generator extracts uppercase JSON markdown fence and prose with bracket tag`() = runTest {
        val generator = LlmScriptGenerator(support)
        val llmConfig = LlmModelConfig(
            baseUrl = server.url("/v1").toString(),
            modelName = "deepseek-chat",
            apiKey = "sk-llm-fence"
        )

        // 1) Uppercase ```JSON fence
        val uppercaseFenceReply = """
            好的，这是生成结果：
            ```JSON
            {
              "episodes": [
                {
                  "episodeNumber": 1,
                  "title": "第1集：大写JSON围栏",
                  "synopsis": "雨夜亮牌",
                  "hookEnding": "黑卡闪光",
                  "shots": [
                    {
                      "scale": "ECU",
                      "camera": "PUSH_IN",
                      "visualPrompt": "黑金卡片特写",
                      "dialogue": "「现在轮到我了！」"
                    }
                  ]
                }
              ]
            }
            ```
        """.trimIndent()
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"choices":[{"message":{"content":${JsonPrimitive(uppercaseFenceReply)}}}]}""")
        )

        val out1 = generator.generateEpisodesAndShots(
            projectId = "p_fence",
            title = "围栏测试",
            genre = DramaGenre.DOMINEERING_CEO,
            premise = "亮牌反转",
            characters = emptyList(),
            episodeCount = 1,
            shotsPerEpisode = 1,
            defaultProviderId = "seedance",
            llmConfig = llmConfig
        )
        assertTrue(out1.usedRemoteLlm)
        assertEquals("第1集：大写JSON围栏", out1.episodes.first().title)

        // 2) Prose containing [标签] before JSON object (no markdown fence)
        val bracketProseReply = """
            [编剧提示] 以下是为您生成的第1集结构化脚本：
            {
              "episodes": [
                {
                  "episodeNumber": 1,
                  "title": "第1集：方括号前缀容错",
                  "synopsis": "正面对峙",
                  "shots": [
                    {
                      "scale": "CU",
                      "camera": "PUSH_IN",
                      "visualPrompt": "主角眼神骤冷",
                      "dialogue": "「你输定了。」"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"choices":[{"message":{"content":${JsonPrimitive(bracketProseReply)}}}]}""")
        )

        val out2 = generator.generateEpisodesAndShots(
            projectId = "p_bracket",
            title = "前缀容错测试",
            genre = DramaGenre.DOMINEERING_CEO,
            premise = "对峙反转",
            characters = emptyList(),
            episodeCount = 1,
            shotsPerEpisode = 1,
            defaultProviderId = "seedance",
            llmConfig = llmConfig
        )
        assertTrue(out2.usedRemoteLlm)
        assertEquals("第1集：方括号前缀容错", out2.episodes.first().title)
    }

    @Test
    fun `splitNovelIntoEpisodes guards blank text and splits single-paragraph short novel into multiple episodes`() = runTest {
        val generator = LlmScriptGenerator(support)
        val project = sampleProject()
        val offlineConfig = LlmModelConfig(apiKey = "")

        // Blank novel throws IllegalArgumentException
        try {
            generator.splitNovelIntoEpisodes(
                config = offlineConfig,
                project = project,
                novelText = "   \n\t  ",
                targetEpisodeCount = 3
            )
            fail("Expected IllegalArgumentException for blank novel text")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        // Single short paragraph split into 4 episodes
        val shortSingleParagraph = "暴雨夜他推开宴会大门亮出黑金令牌全场死寂"
        val results = generator.splitNovelIntoEpisodes(
            config = offlineConfig,
            project = project,
            novelText = shortSingleParagraph,
            targetEpisodeCount = 4
        )
        assertEquals(4, results.size)
        results.forEachIndexed { idx, res ->
            assertFalse(res.usedRemoteLlm)
            assertEquals(idx + 1, res.episode.episodeNumber)
            assertTrue(res.shots.isNotEmpty())
            assertTrue(res.episode.hookEnding.isNotBlank())
            assertTrue(res.storyMemorySummary.isNotBlank())
        }
    }

    @Test
    fun `generateNextEpisodeContinuation falls back safely on remote error and guards negative episode number`() = runTest {
        val generator = LlmScriptGenerator(support)
        val project = sampleProject()
        server.enqueue(MockResponse().setResponseCode(500).setBody("Internal Server Error"))

        val result = generator.generateNextEpisodeContinuation(
            config = LlmModelConfig(
                baseUrl = server.url("/v1").toString(),
                modelName = "deepseek-chat",
                apiKey = "sk-cont-fallback"
            ),
            project = project,
            previousEpisodes = listOf(sampleEpisode(episodeNumber = -2, hookEnding = "绝密U盘曝光")),
            characters = emptyList(),
            scenes = emptyList(),
            previousLastShot = sampleShot(dialogue = "「你究竟是谁？」")
        )

        assertFalse(result.usedRemoteLlm)
        assertEquals(1, result.episode.episodeNumber)
        assertTrue(result.shots.isNotEmpty())
        assertTrue(result.storyMemorySummary.isNotBlank())
    }

    @Test
    fun `llm script generator propagates CancellationException on slow remote call`() = runBlocking {
        val generator = LlmScriptGenerator(support)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeadersDelay(5, TimeUnit.SECONDS)
                .setBody("""{"choices":[{"message":{"content":"{}"}}]}""")
        )

        val job = async(Dispatchers.IO) {
            generator.generateNextEpisodeContinuation(
                config = LlmModelConfig(
                    baseUrl = server.url("/v1").toString(),
                    modelName = "deepseek-chat",
                    apiKey = "sk-cancel-llm"
                ),
                project = sampleProject(),
                previousEpisodes = listOf(sampleEpisode()),
                characters = emptyList(),
                scenes = emptyList()
            )
        }
        delay(200)
        job.cancel(CancellationException("cancel continuation"))
        try {
            job.await()
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }
    }

    // ==================== JsonPathExtractor 边界与非法路径 ====================

    @Test
    fun `json path extractor handles blank paths, negative or invalid array indices, and nested arrays`() {
        assertNull(JsonPathExtractor.parseOrNull(""))
        assertNull(JsonPathExtractor.parseOrNull("   "))

        val root = JsonPathExtractor.parseOrNull(
            """
            {
              "items": ["first", "second"],
              "matrix": [["a0", "a1"], ["b0", "b1"]],
              "emptyVal": null
            }
            """.trimIndent()
        )
        assertNotNull(root)

        assertEquals("", JsonPathExtractor.extractString(null, "items[0]"))
        assertEquals("", JsonPathExtractor.extractString(root, ""))
        assertEquals("", JsonPathExtractor.extractString(root, "   "))
        assertEquals("", JsonPathExtractor.extractString(root, "$"))
        assertEquals("", JsonPathExtractor.extractString(root, "$."))
        assertEquals("", JsonPathExtractor.extractString(root, "items[-1]"))
        assertEquals("", JsonPathExtractor.extractString(root, "items[99]"))
        assertEquals("", JsonPathExtractor.extractString(root, "items[abc]"))
        assertEquals("", JsonPathExtractor.extractString(root, "items[]"))
        assertEquals("", JsonPathExtractor.extractString(root, "items[0"))
        assertEquals("", JsonPathExtractor.extractString(root, "items[0]extra"))
        assertEquals("", JsonPathExtractor.extractString(root, "items]"))
        assertEquals("", JsonPathExtractor.extractString(root, "emptyVal"))

        assertEquals("first", JsonPathExtractor.extractString(root, "items[0]"))
        assertEquals("b0", JsonPathExtractor.extractString(root, "matrix[1][0]"))
    }

    // ==================== DramaPacingDoctor 空分镜与无钩子边界 ====================

    @Test
    fun `drama pacing doctor handles empty shots and flags missing hook ending`() {
        val emptyEp = sampleEpisode(hookEnding = "")
        val emptyReport = DramaPacingDoctor.diagnose(emptyEp, emptyList())
        assertEquals(0, emptyReport.score)
        assertEquals("C 留存偏弱", emptyReport.grade)
        assertTrue(emptyReport.suggestions.isNotEmpty())
        assertTrue(DramaPacingDoctor.autoOptimizePacing(emptyEp, emptyList()).isEmpty())

        val noHookShots = listOf(
            sampleShot(id = "s1", shotIndex = 2, dialogue = "我们明天开会再慢慢商量"),
            sampleShot(id = "s2", shotIndex = -1, dialogue = "好的那就先这样安排吧")
        )
        val noHookReport = DramaPacingDoctor.diagnose(emptyEp, noHookShots)
        assertTrue(noHookReport.score < 50)
        assertTrue(
            "Expected missing hook suggestion, got ${noHookReport.suggestions}",
            noHookReport.suggestions.any { it.contains("片尾缺少强悬念钩子") }
        )

        val optimized = DramaPacingDoctor.autoOptimizePacing(emptyEp, noHookShots)
        assertEquals(2, optimized.size)
        assertEquals(ShotScale.CU, optimized.first().scale)
        assertEquals(CameraMovement.PUSH_IN, optimized.first().cameraMovement)
    }

    // ==================== ProductionPreflightChecker 缺失配置拦截与取消传播 ====================

    @Test
    fun `preflight checker blocks missing api keys and malformed URLs across cloud stages`() = runTest {
        val checker = ProductionPreflightChecker(httpClient)
        val report = checker.runPreflightCheck(
            videoConfig = VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                baseUrl = "https://:8080/v1",
                apiKey = ""
            ),
            backupVideoConfigs = emptyList(),
            imageConfig = ImageModelConfig(
                providerType = ImageProviderType.OPENAI_COMPAT,
                baseUrl = "https://api.example.com/v1",
                apiKey = ""
            ),
            ttsConfig = TtsModelConfig(
                providerType = TtsProviderType.OPENAI_COMPAT_TTS,
                baseUrl = "not-a-url",
                apiKey = "sk-tts"
            ),
            lipSyncConfig = LipSyncModelConfig(
                providerType = LipSyncProviderType.KLING_LIPSYNC,
                baseUrl = "https://api.example.com/v1",
                apiKey = ""
            ),
            imageHostConfig = ImageHostConfig(
                mode = ImageHostMode.LITTERBOX_FREE,
                uploadUrl = "not-valid-url"
            ),
            llmConfig = LlmModelConfig(
                baseUrl = "ftp://invalid.llm",
                apiKey = "sk-llm"
            ),
            probeRemote = false
        )

        assertFalse(report.readyForCloudProduction)
        assertEquals(0, report.overallScore)
        assertTrue(report.items.all { it.status == PreflightStatus.ERROR })
        assertTrue(report.summary.contains("阻塞错误"))
    }

    @Test
    fun `preflight checker propagates CancellationException during slow remote probe`() = runBlocking {
        val checker = ProductionPreflightChecker(httpClient)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeadersDelay(5, TimeUnit.SECONDS)
                .setBody("""{"data":[]}""")
        )

        val job = async(Dispatchers.IO) {
            checker.runPreflightCheck(
                videoConfig = VideoModelConfig(
                    providerType = VideoProviderType.SEEDANCE,
                    baseUrl = server.url("/v1").toString(),
                    apiKey = "sk-video-slow"
                ),
                backupVideoConfigs = emptyList(),
                imageConfig = ImageModelConfig(providerType = ImageProviderType.LOCAL_KEYFRAME),
                ttsConfig = TtsModelConfig(providerType = TtsProviderType.LOCAL_SYNTH_TTS),
                lipSyncConfig = LipSyncModelConfig(providerType = LipSyncProviderType.DISABLED),
                imageHostConfig = ImageHostConfig(mode = ImageHostMode.LITTERBOX_FREE),
                llmConfig = LlmModelConfig(apiKey = ""),
                probeRemote = true
            )
        }
        delay(200)
        job.cancel(CancellationException("cancel preflight probe"))
        try {
            job.await()
            fail("Expected CancellationException from preflight probe")
        } catch (_: CancellationException) {
            // expected
        }
    }

    // ==================== PromptCompiler & LocalDemoVideoAdapter 边界防护 ====================

    @Test
    fun `prompt compiler and local demo adapter handle blank fields safely`() = runTest {
        val blankShot = sampleShot(visualPrompt = "   ", dialogue = "", emotionMood = "")
        val blankChar = CharacterAsset(
            id = "c_blank",
            projectId = "proj_audit",
            name = "   ",
            roleTag = "  男主  ",
            appearancePrompt = "",
            wardrobePrompt = ""
        )
        val compiledChinese = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = sampleProject(),
            shot = blankShot,
            characters = listOf(blankChar),
            scene = null
        )
        assertTrue(compiledChinese.contains("未命名角色"))
        assertTrue(compiledChinese.contains("竖屏微短剧核心冲突画面"))

        val memory = PromptCompiler.buildStoryMemorySummary(
            listOf(sampleEpisode(title = "  ", synopsis = "  ", hookEnding = ""))
        )
        assertTrue(memory.contains("第1集《第1集》"))

        val adapter = LocalDemoVideoAdapter(LocalDramaVideoSynthesizer(), tempDir)
        val pollResult = adapter.pollStatus(
            config = VideoModelConfig(providerType = VideoProviderType.LOCAL_DEMO),
            submission = VideoTaskSubmission(taskId = "local_empty", immediateVideoUrl = "   ")
        )
        assertEquals(RemoteTaskPhase.FAILED, pollResult.phase)
        assertTrue(pollResult.errorMessage.isNotBlank())
    }
}
