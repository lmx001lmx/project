package com.huangguo.drama.data.remote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class CharacterTurnaroundEngineTest {

    private lateinit var server: MockWebServer
    private lateinit var httpClient: OkHttpClient
    private lateinit var support: HttpAdapterSupport
    private lateinit var tempDir: File

    private val heroCharacter = CharacterAsset(
        id = "char_hero",
        projectId = "proj_01",
        name = "沈砚",
        roleTag = "男主",
        appearancePrompt = "剑眉星目，短黑狼尾碎发，左眉尾一道细微旧疤",
        wardrobePrompt = "深灰羊毛长风衣配黑色高领针织衫与银色怀表链",
        referenceImageUrl = "https://cdn.example.com/portraits/shenyan_front.png",
        outfitState = "雨夜湿发，风衣肩部微湿"
    )

    private val heroineCharacter = CharacterAsset(
        id = "char_heroine",
        projectId = "proj_01",
        name = "苏清禾",
        roleTag = "女主",
        appearancePrompt = "清冷杏眼，齐肩黑直发，耳垂珍珠小耳钉",
        wardrobePrompt = "米白色法式风衣配酒红丝巾",
        referenceImageUrl = "",
        outfitState = "宴会离场，丝巾微松"
    )

    private val sampleProject = DramaProject(
        id = "proj_01",
        title = "雨夜归途",
        genre = DramaGenre.ANCIENT_MYSTERY,
        logline = "雨夜港城迷局，两位主角抽丝剥茧追寻真相",
        visualStyle = "35mm 真人写实电影质感，冷青与暖金强对比",
        aspectRatio = "16:9",
        storyBibleNotes = "1998年南方港城雨季，复古胶片颗粒感与潮湿霓虹街景"
    )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        httpClient = OkHttpClient()
        support = HttpAdapterSupport(httpClient)
        tempDir = Files.createTempDirectory("huangguo_turnaround_test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `offline mode without api key renders valid 1280x720 png with no tmp leftover`() = runTest {
        val service = ImageGenerationService(support, tempDir)
        val outputFile = File(tempDir, "turnaround/char_hero_sheet.png")
        val offlineConfig = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = "https://api.example.com/v1",
            modelName = "seedream-3",
            apiKey = "",
            size = "720x1280"
        )

        val result = service.generateCharacterTurnaroundSheet(
            config = offlineConfig,
            character = heroCharacter,
            projectStyle = sampleProject.visualStyle,
            outputFile = outputFile,
            storyBibleNotes = sampleProject.storyBibleNotes,
            customNegativePrompt = "低清模糊, 卡通脸"
        )

        assertTrue("Expected offline turnaround generation to succeed", result.isSuccess)
        val generated = result.getOrThrow()
        assertEquals(outputFile.absolutePath, generated.absolutePath)
        assertTrue("Output PNG should exist", generated.exists())
        assertTrue("Output PNG should be non-empty", generated.length() > 64L)

        // Verify PNG magic signature
        val header = generated.readBytes().take(8).toByteArray()
        assertArrayEquals(PNG_MAGIC_HEADER, header)

        // Verify decoded bitmap dimensions are 1280x720
        val decoded = BitmapFactory.decodeFile(generated.absolutePath)
        assertNotNull("Decoded bitmap should not be null", decoded)
        assertEquals(1280, decoded!!.width)
        assertEquals(720, decoded.height)
        decoded.recycle()

        // Verify no .tmp files remain
        val tmpLeftovers = outputFile.parentFile!!.listFiles().orEmpty()
            .filter { it.name.endsWith(".tmp") }
        assertTrue("Expected no .tmp leftover files, found: $tmpLeftovers", tmpLeftovers.isEmpty())
    }

    @Test
    fun `offline mode safely loads local portrait thumbnail if available`() = runTest {
        val localPortraitFile = File(tempDir, "local_hero_portrait.png")
        val thumbBmp = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888)
        thumbBmp.eraseColor(Color.rgb(90, 120, 160))
        FileOutputStream(localPortraitFile).use { fos ->
            thumbBmp.compress(Bitmap.CompressFormat.PNG, 90, fos)
        }
        thumbBmp.recycle()

        val localRefCharacter = heroCharacter.copy(referenceImageUrl = localPortraitFile.absolutePath)
        val service = ImageGenerationService(support, tempDir)
        val outputFile = File(tempDir, "turnaround_with_thumb.png")
        val localConfig = ImageModelConfig(
            providerType = ImageProviderType.LOCAL_KEYFRAME,
            apiKey = ""
        )

        val result = service.generateCharacterTurnaroundSheet(
            config = localConfig,
            character = localRefCharacter,
            projectStyle = sampleProject.visualStyle,
            outputFile = outputFile,
            storyBibleNotes = sampleProject.storyBibleNotes
        )

        assertTrue(result.isSuccess)
        assertTrue(outputFile.exists() && outputFile.length() > 64L)
        assertFalse(File(outputFile.parentFile, "${outputFile.name}.tmp").exists())
    }

    @Test
    fun `online openai compat mode sends turnaround keywords referenceImageUrl 16_9 size and downloads atomically`() = runTest {
        val fakePngBytes = PNG_MAGIC_HEADER + byteArrayOf(0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F)
        val downloadUrl = server.url("/cdn/turnaround_shenyan.png").toString()

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":[{"url":"$downloadUrl"}]}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/png")
                .setBody(Buffer().write(fakePngBytes))
        )

        val service = ImageGenerationService(support, tempDir)
        val outputFile = File(tempDir, "remote_sheet/shenyan_turnaround.png")
        val onlineConfig = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = server.url("/api/v3").toString(),
            modelName = "doubao-seedream-3-0-t2i-250415",
            apiKey = "sk-turnaround-live-test",
            size = "720x1280"
        )

        val result = service.generateCharacterTurnaroundSheet(
            config = onlineConfig,
            character = heroCharacter,
            projectStyle = sampleProject.visualStyle,
            outputFile = outputFile,
            storyBibleNotes = sampleProject.storyBibleNotes,
            customNegativePrompt = "夸张磨皮, 畸变手"
        )

        assertTrue("Expected online turnaround generation to succeed", result.isSuccess)
        val savedFile = result.getOrThrow()
        assertEquals(outputFile.absolutePath, savedFile.absolutePath)
        assertTrue(savedFile.exists())
        assertArrayEquals(fakePngBytes, savedFile.readBytes())
        assertFalse(File(savedFile.parentFile, "${savedFile.name}.tmp").exists())

        val genReq = server.takeRequest()
        assertEquals("POST", genReq.method)
        assertEquals("/api/v3/images/generations", genReq.path)
        assertEquals("Bearer sk-turnaround-live-test", genReq.getHeader("Authorization"))

        val body = genReq.body.readUtf8()
        assertTrue("Expected 16:9 1280x720 size in request body: $body", body.contains("\"size\":\"1280x720\""))
        assertTrue("Expected front view keyword in prompt", body.contains("front view"))
        assertTrue("Expected three-quarter view keyword in prompt", body.contains("three-quarter view"))
        assertTrue("Expected side profile view keyword in prompt", body.contains("side profile view"))
        assertTrue("Expected back view keyword in prompt", body.contains("back view"))
        assertTrue("Expected outfitState in prompt", body.contains("雨夜湿发，风衣肩部微湿"))
        assertTrue("Expected projectStyle in prompt", body.contains("35mm 真人写实电影质感"))
        assertTrue("Expected storyBibleNotes in prompt", body.contains("1998年南方港城雨季"))
        assertTrue("Expected customNegativePrompt in prompt", body.contains("夸张磨皮, 畸变手"))
        assertTrue(
            "Expected character.referenceImageUrl passed as image",
            body.contains("\"image\":\"${heroCharacter.referenceImageUrl}\"")
        )
        assertTrue(
            "Expected character.referenceImageUrl passed in image_urls",
            body.contains("\"image_urls\":[\"${heroCharacter.referenceImageUrl}\"]")
        )

        val dlReq = server.takeRequest()
        assertEquals("GET", dlReq.method)
        assertEquals("/cdn/turnaround_shenyan.png", dlReq.path)
    }

    @Test
    fun `prompt compiler buildTurnaroundConsistencyHint returns exact hint on hit and empty on miss`() {
        val chars = listOf(heroCharacter, heroineCharacter)

        val hitSingle = PromptCompiler.buildTurnaroundConsistencyHint(
            characters = chars,
            turnaroundCharacterIds = setOf("char_hero")
        )
        assertTrue(hitSingle.isNotEmpty())
        assertTrue(hitSingle.contains("沈砚"))
        assertTrue(hitSingle.contains("雨夜湿发，风衣肩部微湿"))
        assertFalse(hitSingle.contains("苏清禾"))
        assertTrue(hitSingle.contains("front") && hitSingle.contains("side profile") && hitSingle.contains("back"))
        assertTrue(hitSingle.contains("正面") && hitSingle.contains("侧面") && hitSingle.contains("背影"))

        val hitMultiple = PromptCompiler.buildTurnaroundConsistencyHint(
            characters = chars,
            turnaroundCharacterIds = setOf("char_hero", "char_heroine")
        )
        assertTrue(hitMultiple.contains("沈砚"))
        assertTrue(hitMultiple.contains("苏清禾"))

        val miss = PromptCompiler.buildTurnaroundConsistencyHint(
            characters = chars,
            turnaroundCharacterIds = setOf("char_nonexistent")
        )
        assertEquals("", miss)

        assertEquals(
            "",
            PromptCompiler.buildTurnaroundConsistencyHint(
                characters = chars,
                turnaroundCharacterIds = emptySet()
            )
        )
        assertEquals(
            "",
            PromptCompiler.buildTurnaroundConsistencyHint(
                characters = emptyList(),
                turnaroundCharacterIds = setOf("char_hero")
            )
        )
    }

    @Test
    fun `prompt compiler preserves backward compatibility and injects turnaround hint when requested`() {
        val shot = StoryboardShot(
            id = "shot_01",
            episodeId = "ep_01",
            projectId = "proj_01",
            shotIndex = 1,
            scale = ShotScale.MS,
            cameraMovement = CameraMovement.PUSH_IN,
            characterIds = listOf("char_hero"),
            visualPrompt = "沈砚在霓虹雨巷中缓缓转身回望镜头",
            dialogue = "你还是来了。"
        )
        val chars = listOf(heroCharacter, heroineCharacter)

        // Backward-compatible calls without turnaroundCharacterIds
        val legacyShotCompiled = PromptCompiler.compileShotPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = sampleProject,
            shot = shot,
            characters = chars
        )
        assertFalse(legacyShotCompiled.prompt.contains("多角度三视图一致性锚定"))

        val legacyVideoPrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.RUNWAY,
            project = sampleProject,
            shot = shot,
            characters = chars
        )
        assertFalse(legacyVideoPrompt.contains("Turnaround Consistency:"))

        val legacyKeyframePrompt = PromptCompiler.compileKeyframePrompt(
            project = sampleProject,
            shot = shot,
            characters = chars
        )
        assertFalse(legacyKeyframePrompt.contains("多角度三视图一致性锚定"))

        // Calls with matching turnaroundCharacterIds
        val anchoredShotCompiled = PromptCompiler.compileShotPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = sampleProject,
            shot = shot,
            characters = chars,
            turnaroundCharacterIds = setOf("char_hero")
        )
        assertTrue(anchoredShotCompiled.prompt.contains("【角色三视图多角度锚定】"))
        assertTrue(anchoredShotCompiled.prompt.contains("沈砚"))

        val anchoredRunwayPrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.RUNWAY,
            project = sampleProject,
            shot = shot,
            characters = chars,
            turnaroundCharacterIds = setOf("char_hero")
        )
        assertTrue(anchoredRunwayPrompt.contains("Turnaround Consistency:"))
        assertTrue(anchoredRunwayPrompt.contains("Multi-angle turnaround consistency lock"))

        val anchoredKeyframePrompt = PromptCompiler.compileKeyframePrompt(
            project = sampleProject,
            shot = shot,
            characters = chars,
            turnaroundCharacterIds = setOf("char_hero")
        )
        assertTrue(anchoredKeyframePrompt.contains("多角度三视图一致性锚定"))

        // Active shot character is char_hero only, so passing char_heroine should NOT inject hint
        val unmatchedShotCompiled = PromptCompiler.compileShotPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = sampleProject,
            shot = shot,
            characters = chars,
            turnaroundCharacterIds = setOf("char_heroine")
        )
        assertFalse(unmatchedShotCompiled.prompt.contains("【角色三视图多角度锚定】"))
    }

    companion object {
        private val PNG_MAGIC_HEADER = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
        )
    }
}
