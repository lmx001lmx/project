package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.SceneAsset
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class ImageGenerationServiceTest {

    private lateinit var server: MockWebServer
    private lateinit var httpClient: OkHttpClient
    private lateinit var support: HttpAdapterSupport
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        httpClient = OkHttpClient()
        support = HttpAdapterSupport(httpClient)
        tempDir = Files.createTempDirectory("huangguo_keyframes_test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `openai compat generates image url and downloads png to local file`() = runTest {
        val fakePngBytes = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x01, 0x02, 0x03, 0x04
        )
        val imageDownloadUrl = server.url("/cdn/keyframe_01.png").toString()

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":[{"url":"$imageDownloadUrl"}]}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/png")
                .setBody(Buffer().write(fakePngBytes))
        )

        val service = ImageGenerationService(support, tempDir)
        val config = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = server.url("/api/v3").toString(),
            modelName = "doubao-seedream-3-0-t2i-250415",
            apiKey = "sk-openai-img-test",
            size = "720x1280"
        )

        val result = service.generateKeyframe(
            config = config,
            prompt = "暴雨霓虹天台，男女主对峙特写",
            shotLabel = "第1集 镜1",
            outputName = "ep1_shot1"
        )

        assertTrue(result.usedRemote)
        assertEquals(imageDownloadUrl, result.remoteUrl)
        assertTrue(result.localFile.exists())
        assertEquals("ep1_shot1.png", result.localFile.name)
        assertArrayEquals(fakePngBytes, result.localFile.readBytes())

        val genReq = server.takeRequest()
        assertEquals("POST", genReq.method)
        assertEquals("/api/v3/images/generations", genReq.path)
        assertEquals("Bearer sk-openai-img-test", genReq.getHeader("Authorization"))
        val genBody = genReq.body.readUtf8()
        assertTrue(genBody.contains("doubao-seedream-3-0-t2i-250415"))
        assertTrue(genBody.contains("720x1280"))
        assertTrue(genBody.contains("\"n\":1"))

        val downloadReq = server.takeRequest()
        assertEquals("GET", downloadReq.method)
        assertEquals("/cdn/keyframe_01.png", downloadReq.path)
    }

    @Test
    fun `generated image can be downloaded from another local http endpoint without model credentials`() = runTest {
        MockWebServer().use { media ->
            val imageUrl = media.url("/image.png").toString()
            val bytes = byteArrayOf(1, 2, 3, 4)
            server.enqueue(MockResponse().setBody("""{"data":[{"url":"$imageUrl"}]}"""))
            media.enqueue(MockResponse().setBody(Buffer().write(bytes)))
            val service = ImageGenerationService(support, tempDir)
            val result = service.generateKeyframe(
                config = ImageModelConfig(
                    providerType = ImageProviderType.OPENAI_COMPAT,
                    baseUrl = server.url("/v1").toString(),
                    modelName = "image-test",
                    apiKey = "sk-image-test"
                ),
                prompt = "漫画分格",
                shotLabel = "第一格",
                outputName = "local_media"
            )
            assertArrayEquals(bytes, result.localFile.readBytes())
            assertEquals(1, server.requestCount)
            assertEquals(null, media.takeRequest().getHeader("Authorization"))
        }
    }

    @Test
    fun `openai compat includes image and image_urls when referenceImageUrls provided`() = runTest {
        val fakePngBytes = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x05, 0x06, 0x07, 0x08
        )
        val imageDownloadUrl = server.url("/cdn/keyframe_ref.png").toString()
        val ref1 = "https://img.cdn.example.com/char_lead_01.png"
        val ref2 = "https://img.cdn.example.com/scene_rooftop_02.png"

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":[{"url":"$imageDownloadUrl"}]}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/png")
                .setBody(Buffer().write(fakePngBytes))
        )

        val service = ImageGenerationService(support, tempDir)
        val config = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = server.url("/api/v3").toString(),
            modelName = "doubao-seedream-3-0-t2i-250415",
            apiKey = "sk-openai-ref-test",
            size = "720x1280"
        )

        val result = service.generateKeyframe(
            config = config,
            prompt = "女主雨中回头，保持角色一致性",
            shotLabel = "第1集 镜2",
            outputName = "ep1_shot2_ref",
            referenceImageUrls = listOf(ref1, ref2)
        )

        assertTrue(result.usedRemote)
        assertEquals(imageDownloadUrl, result.remoteUrl)
        assertArrayEquals(fakePngBytes, result.localFile.readBytes())

        val genReq = server.takeRequest()
        assertEquals("/api/v3/images/generations", genReq.path)
        val genBody = genReq.body.readUtf8()
        assertTrue(genBody.contains("\"image\":\"$ref1\""))
        assertTrue(genBody.contains("\"image_urls\":[\"$ref1\",\"$ref2\"]"))
    }

    @Test
    fun `dashscope wanx submits async task polls until succeeded and downloads png`() = runTest {
        val fakePngBytes = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x10, 0x20, 0x30, 0x40
        )
        val ossImageUrl = server.url("/oss/wanx_result.png").toString()

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"output":{"task_id":"wanx_img_task_99","task_status":"PENDING"}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"output":{"task_id":"wanx_img_task_99","task_status":"RUNNING"}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"output":{"task_id":"wanx_img_task_99","task_status":"SUCCEEDED","results":[{"url":"$ossImageUrl"}]}}"""
                )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/png")
                .setBody(Buffer().write(fakePngBytes))
        )

        val service = ImageGenerationService(support, tempDir)
        val config = ImageModelConfig(
            providerType = ImageProviderType.DASHSCOPE_WANX_IMG,
            baseUrl = server.url("").toString(),
            modelName = "wanx2.1-t2i-turbo",
            apiKey = "sk-dashscope-img-key",
            size = "720x1280"
        )

        val result = service.generateKeyframe(
            config = config,
            prompt = "长安古街红灯笼细雨，古装女侠回眸",
            shotLabel = "第2集 镜3",
            outputName = "ep2_shot3.png"
        )

        assertTrue(result.usedRemote)
        assertEquals(ossImageUrl, result.remoteUrl)
        assertTrue(result.localFile.exists())
        assertArrayEquals(fakePngBytes, result.localFile.readBytes())

        val submitReq = server.takeRequest()
        assertEquals("POST", submitReq.method)
        assertEquals("/api/v1/services/aigc/text2image/image-synthesis", submitReq.path)
        assertEquals("enable", submitReq.getHeader("X-DashScope-Async"))
        assertEquals("Bearer sk-dashscope-img-key", submitReq.getHeader("Authorization"))
        val submitBody = submitReq.body.readUtf8()
        assertTrue(submitBody.contains("wanx2.1-t2i-turbo"))
        assertTrue(submitBody.contains("720*1280"))

        val pollReq1 = server.takeRequest()
        assertEquals("GET", pollReq1.method)
        assertEquals("/api/v1/tasks/wanx_img_task_99", pollReq1.path)

        val pollReq2 = server.takeRequest()
        assertEquals("GET", pollReq2.method)
        assertEquals("/api/v1/tasks/wanx_img_task_99", pollReq2.path)

        val dlReq = server.takeRequest()
        assertEquals("GET", dlReq.method)
        assertEquals("/oss/wanx_result.png", dlReq.path)
    }

    @Test
    fun `dashscope wanx includes ref_img in input when referenceImageUrls provided`() = runTest {
        val fakePngBytes = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x11, 0x22, 0x33, 0x44
        )
        val ossImageUrl = server.url("/oss/wanx_ref_result.png").toString()
        val refUrl = "https://img.cdn.example.com/wanx_ref_char.png"

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"output":{"task_id":"wanx_ref_task_01","task_status":"PENDING"}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"output":{"task_id":"wanx_ref_task_01","task_status":"SUCCEEDED","results":[{"url":"$ossImageUrl"}]}}"""
                )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/png")
                .setBody(Buffer().write(fakePngBytes))
        )

        val service = ImageGenerationService(support, tempDir)
        val config = ImageModelConfig(
            providerType = ImageProviderType.DASHSCOPE_WANX_IMG,
            baseUrl = server.url("").toString(),
            modelName = "wanx2.1-t2i-turbo",
            apiKey = "sk-dashscope-ref-key",
            size = "720x1280"
        )

        val result = service.generateKeyframe(
            config = config,
            prompt = "古装女侠竹林持剑",
            shotLabel = "第2集 镜4",
            outputName = "ep2_shot4_ref.png",
            referenceImageUrls = listOf(refUrl)
        )

        assertTrue(result.usedRemote)
        assertEquals(ossImageUrl, result.remoteUrl)
        val submitReq = server.takeRequest()
        val submitBody = submitReq.body.readUtf8()
        assertTrue(submitBody.contains("\"ref_img\":\"$refUrl\""))
    }

    @Test
    fun `dashscope wanx fails fast when poll response misses task_status`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"output":{"task_id":"wanx_bad_poll"}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"output":{}}""")
        )

        val service = ImageGenerationService(support, tempDir)
        val config = ImageModelConfig(
            providerType = ImageProviderType.DASHSCOPE_WANX_IMG,
            baseUrl = server.url("").toString(),
            apiKey = "sk-dashscope-img-key"
        )

        try {
            service.generateKeyframe(
                config = config,
                prompt = "测试空状态",
                shotLabel = "镜1",
                outputName = "bad_poll"
            )
            fail("Expected AdapterException when task_status is missing")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("task_status"))
        }
    }

    @Test
    fun `openai compat cleans up temp file when image download returns empty body`() = runTest {
        val imageDownloadUrl = server.url("/cdn/empty.png").toString()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":[{"url":"$imageDownloadUrl"}]}""")
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))

        val service = ImageGenerationService(support, tempDir)
        val config = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = server.url("/api/v3").toString(),
            apiKey = "sk-test"
        )

        try {
            service.generateKeyframe(
                config = config,
                prompt = "测试空图片",
                shotLabel = "镜1",
                outputName = "empty_img"
            )
            fail("Expected AdapterException on empty image bytes")
        } catch (_: AdapterException) {
            assertFalse(File(tempDir, "empty_img.png").exists())
            assertFalse(File(tempDir, "empty_img.png.tmp").exists())
        }
    }

    @Test
    fun `image host uploader uploads multipart form and extracts public url via json path`() = runTest {
        val sampleFile = File(tempDir, "frame_upload.png").apply {
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x7F))
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"status":true,"data":{"links":{"url":"https://img.cdn.example.com/public/frame_upload.png"}}}""")
        )

        val uploader = ImageHostUploader(httpClient)
        val hostConfig = ImageHostConfig(
            uploadUrl = server.url("/api/v1/upload").toString(),
            apiKey = "host_token_abc",
            authHeaderName = "X-Api-Token",
            authValuePrefix = "Token ",
            formFieldName = "image_file",
            responseUrlJsonPath = "data.links.url"
        )

        val publicUrl = uploader.uploadImage(hostConfig, sampleFile)
        assertEquals("https://img.cdn.example.com/public/frame_upload.png", publicUrl)

        val uploadReq = server.takeRequest()
        assertEquals("POST", uploadReq.method)
        assertEquals("/api/v1/upload", uploadReq.path)
        assertEquals("Token host_token_abc", uploadReq.getHeader("X-Api-Token"))
        val contentType = uploadReq.getHeader("Content-Type").orEmpty()
        assertTrue(contentType.startsWith("multipart/form-data"))
        val multipartRaw = uploadReq.body.readUtf8()
        assertTrue(multipartRaw.contains("name=\"image_file\""))
        assertTrue(multipartRaw.contains("filename=\"frame_upload.png\""))
    }

    @Test
    fun `image host uploader uploadFile uploads audio file and extracts public url`() = runTest {
        val sampleAudio = File(tempDir, "dialogue_ep1_s1.wav").apply {
            writeBytes("RIFF____WAVEfmt ".toByteArray(Charsets.US_ASCII))
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":{"url":"https://media.cdn.example.com/audio/dialogue_ep1_s1.wav"}}""")
        )

        val uploader = ImageHostUploader(httpClient)
        val hostConfig = ImageHostConfig(
            uploadUrl = server.url("/api/v1/files").toString(),
            apiKey = "audio_host_token",
            authHeaderName = "Authorization",
            authValuePrefix = "Bearer ",
            formFieldName = "file",
            responseUrlJsonPath = "data.url"
        )

        val publicUrl = uploader.uploadFile(hostConfig, sampleAudio, "audio/wav")
        assertEquals("https://media.cdn.example.com/audio/dialogue_ep1_s1.wav", publicUrl)

        val uploadReq = server.takeRequest()
        assertEquals("POST", uploadReq.method)
        assertEquals("/api/v1/files", uploadReq.path)
        assertEquals("Bearer audio_host_token", uploadReq.getHeader("Authorization"))
        val multipartRaw = uploadReq.body.readUtf8()
        assertTrue(multipartRaw.contains("name=\"file\""))
        assertTrue(multipartRaw.contains("filename=\"dialogue_ep1_s1.wav\""))
        assertTrue(multipartRaw.contains("Content-Type: audio/wav"))
    }

    @Test
    fun `image host uploader throws AdapterException on invalid uploadUrl`() = runTest {
        val sampleFile = File(tempDir, "frame_invalid_url.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val uploader = ImageHostUploader(httpClient)
        val hostConfig = ImageHostConfig(uploadUrl = "invalid-url-without-scheme")

        try {
            uploader.uploadImage(hostConfig, sampleFile)
            fail("Expected AdapterException on invalid uploadUrl")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("图床上传地址无效"))
        }
    }

    @Test
    fun `local keyframe fallback renders png file when api key is missing`() = runTest {
        val service = ImageGenerationService(support, tempDir)
        val config = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = server.url("/api/v3").toString(),
            apiKey = ""
        )

        val result = service.generateKeyframe(
            config = config,
            prompt = "霓虹雨夜追逐镜头",
            shotLabel = "第1集 镜0",
            outputName = "local_fallback"
        )

        assertFalse(result.usedRemote)
        assertEquals("", result.remoteUrl)
        assertTrue(result.localFile.exists())
        assertTrue(result.localFile.length() > 0L)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `generateCharacterPortrait compiles turnaround prompt and passes referenceImageUrl`() = runTest {
        val fakePngBytes = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x21, 0x22, 0x23, 0x24
        )
        val portraitDownloadUrl = server.url("/cdn/char_sheet_ly.png").toString()
        val refUrl = "https://img.cdn.example.com/base_face_ly.png"

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":[{"url":"$portraitDownloadUrl"}]}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/png")
                .setBody(Buffer().write(fakePngBytes))
        )

        val service = ImageGenerationService(support, tempDir)
        val config = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = server.url("/api/v3").toString(),
            modelName = "doubao-seedream-3-0-t2i-250415",
            apiKey = "sk-portrait-key",
            size = "720x1280"
        )
        val character = CharacterAsset(
            id = "char_ly",
            projectId = "proj_1",
            name = "林渊",
            roleTag = "男主",
            appearancePrompt = "27岁剑眉星目冷峻青年",
            wardrobePrompt = "玄黑金线立领风衣",
            referenceImageUrl = refUrl
        )
        val project = DramaProject(
            id = "proj_1",
            title = "战神归来",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "暴雨夜亮黑金令",
            visualStyle = "电影级暗金写实短剧质感",
            aspectRatio = "9:16"
        )

        val result: ImageGenerationResult = service.generateCharacterPortrait(
            config = config,
            character = character,
            project = project,
            outputFileName = "char_portrait_ly"
        )

        assertTrue(result.usedRemote)
        assertEquals(portraitDownloadUrl, result.remoteUrl)
        assertEquals("char_portrait_ly.png", result.localFile.name)
        assertArrayEquals(fakePngBytes, result.localFile.readBytes())

        val genReq = server.takeRequest()
        val genBody = genReq.body.readUtf8()
        assertTrue(genBody.contains("三视图设定表"))
        assertTrue(genBody.contains("林渊"))
        assertTrue(genBody.contains("27岁剑眉星目冷峻青年"))
        assertTrue(genBody.contains("玄黑金线立领风衣"))
        assertTrue(genBody.contains("电影级暗金写实短剧质感"))
        assertTrue(genBody.contains("无任何水印"))
        assertTrue(genBody.contains("\"image\":\"$refUrl\""))
        assertTrue(genBody.contains("\"image_urls\":[\"$refUrl\"]"))
    }

    @Test
    fun `generateSceneConceptArt compiles empty 9_16 scene prompt and passes referenceImageUrl`() = runTest {
        val fakePngBytes = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x31, 0x32, 0x33, 0x34
        )
        val conceptDownloadUrl = server.url("/cdn/scene_rooftop.png").toString()
        val refUrl = "https://img.cdn.example.com/scene_ref_rooftop.png"

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":[{"url":"$conceptDownloadUrl"}]}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/png")
                .setBody(Buffer().write(fakePngBytes))
        )

        val service = ImageGenerationService(support, tempDir)
        val config = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = server.url("/api/v3").toString(),
            modelName = "doubao-seedream-3-0-t2i-250415",
            apiKey = "sk-scene-key",
            size = "720x1280"
        )
        val scene = SceneAsset(
            id = "scene_01",
            projectId = "proj_1",
            name = "暴雨天穹大厦门口",
            environmentPrompt = "金融中心大理石正门，暴雨倾盆与霓虹倒影",
            lightingStyle = "冷青雨夜与暖金大厅逆光",
            referenceImageUrl = refUrl
        )
        val project = DramaProject(
            id = "proj_1",
            title = "战神归来",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "暴雨夜亮黑金令",
            visualStyle = "电影级暗金写实短剧质感",
            aspectRatio = "9:16"
        )

        val result: ImageGenerationResult = service.generateSceneConceptArt(
            config = config,
            scene = scene,
            project = project,
            outputFileName = "scene_concept_01"
        )

        assertTrue(result.usedRemote)
        assertEquals(conceptDownloadUrl, result.remoteUrl)
        assertEquals("scene_concept_01.png", result.localFile.name)
        assertArrayEquals(fakePngBytes, result.localFile.readBytes())

        val genReq = server.takeRequest()
        val genBody = genReq.body.readUtf8()
        assertTrue(genBody.contains("9:16"))
        assertTrue(genBody.contains("空镜场景概念图"))
        assertTrue(genBody.contains("无人物占位"))
        assertTrue(genBody.contains("无任何水印"))
        assertTrue(genBody.contains("暴雨天穹大厦门口"))
        assertTrue(genBody.contains("冷青雨夜与暖金大厅逆光"))
        assertTrue(genBody.contains("电影级暗金写实短剧质感"))
        assertTrue(genBody.contains("\"image\":\"$refUrl\""))
    }

    @Test
    fun `character portrait and scene concept art fall back locally when api key blank`() = runTest {
        val service = ImageGenerationService(support, tempDir)
        val config = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = server.url("/api/v3").toString(),
            apiKey = ""
        )
        val project = DramaProject(
            id = "proj_local",
            title = "离线短剧",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "长安迷案"
        )
        val character = CharacterAsset(
            id = "char_1",
            projectId = "proj_local",
            name = "谢无咎",
            roleTag = "男主",
            appearancePrompt = "玄衣少卿",
            wardrobePrompt = "暗纹飞鱼服"
        )
        val scene = SceneAsset(
            id = "scene_1",
            projectId = "proj_local",
            name = "雨夜朱雀古街",
            environmentPrompt = "青石板长街与红灯笼"
        )

        val portraitRes = service.generateCharacterPortrait(config, character, project, "local_char_1")
        val sceneRes = service.generateSceneConceptArt(config, scene, project, "local_scene_1")

        assertFalse(portraitRes.usedRemote)
        assertTrue(portraitRes.localFile.exists() && portraitRes.localFile.length() > 0L)
        assertFalse(sceneRes.usedRemote)
        assertTrue(sceneRes.localFile.exists() && sceneRes.localFile.length() > 0L)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `generateKeyframe filters local file paths so valid remote reference URLs are preserved`() = runTest {
        val fakePngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01)
        val downloadUrl = server.url("/cdn/kf_filtered.png").toString()
        val remoteRef = "https://img.cdn.example.com/char_valid.png"

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"url":"$downloadUrl"}]}"""))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/png")
                .setBody(Buffer().write(fakePngBytes))
        )

        val service = ImageGenerationService(support, tempDir)
        val config = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = server.url("/api/v3").toString(),
            modelName = "doubao-seedream-3-0-t2i-250415",
            apiKey = "sk-ref-key",
            size = "1280x720"
        )
        val result = service.generateKeyframe(
            config = config,
            prompt = "测试首帧",
            shotLabel = "S01",
            outputName = "kf_filtered",
            referenceImageUrls = listOf("/data/user/0/app/files/local_only.png", remoteRef)
        )
        assertTrue(result.usedRemote)
        val genReq = server.takeRequest()
        val genBody = genReq.body.readUtf8()
        assertTrue(genBody.contains(remoteRef))
        assertFalse(genBody.contains("local_only.png"))
    }

    @Test
    fun `CDN retries do not repeat the paid generation request`() = runTest {
        val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01)
        val downloadUrl = server.url("/cdn/retry.png").toString()
        server.enqueue(MockResponse().setBody("""{"data":[{"url":"$downloadUrl"}]}"""))
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(bytes)))

        val result = ImageGenerationService(support, tempDir).generateKeyframe(
            config = ImageModelConfig(
                providerType = ImageProviderType.OPENAI_COMPAT,
                baseUrl = server.url("/api/v3").toString(),
                modelName = "doubao-seedream-3-0-t2i-250415",
                apiKey = "sk-test",
                size = "1280x720"
            ),
            prompt = "测试下载恢复",
            shotLabel = "S01",
            outputName = "retry_download"
        )

        assertTrue(result.localFile.readBytes().contentEquals(bytes))
        assertEquals(3, server.requestCount)
        assertEquals("POST", server.takeRequest().method)
        assertEquals("GET", server.takeRequest().method)
        assertEquals("GET", server.takeRequest().method)
    }

    @Test
    fun `buildCharacterPortraitPrompt appends customNegativePrompt`() {
        val service = ImageGenerationService(support, tempDir)
        val project = DramaProject(
            id = "proj_neg",
            title = "古装正剧",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "长安悬案",
            aspectRatio = "16:9"
        )
        val character = CharacterAsset(
            id = "c_neg",
            projectId = "proj_neg",
            name = "沈砚",
            roleTag = "主角",
            appearancePrompt = "清瘦书生",
            wardrobePrompt = "青色直裰长衫"
        )
        val prompt = service.buildCharacterPortraitPrompt(
            character = character,
            project = project,
            customNegativePrompt = "现代眼镜，西装领带"
        )
        assertTrue(prompt.contains("现代眼镜"))
        assertTrue(prompt.contains("西装领带"))
    }
}
