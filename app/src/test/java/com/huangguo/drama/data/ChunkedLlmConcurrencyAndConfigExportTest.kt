package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.ProductionProfilePreset
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.remote.AdapterException
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.LocalDemoVideoAdapter
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class ChunkedLlmConcurrencyAndConfigExportTest {

    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = File(context.cacheDir, "chunked_llm_test_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        db.close()
        testRootDir.deleteRecursively()
    }

    @Test
    fun `splitLongChapterIntoChunks splits 5000 plus chars by paragraphs without losing content`() {
        val generator = LlmScriptGenerator(HttpAdapterSupport(OkHttpClient()))
        val paragraphs = (1..24).map { idx ->
            val tag = "【段落${idx.toString().padStart(2, '0')}】"
            val body = "暮色沉沉压在青石长街之上，林渊缓步推开朱漆大门，听见堂内传来低沉的议论声与雨滴敲打檐瓦的回响。".repeat(5)
            "$tag$body"
        }
        val longChapter = paragraphs.joinToString("\n\n")
        assertTrue("Expected > 5000 chars, actual=${longChapter.length}", longChapter.length > 5000)

        val chunks = generator.splitLongChapterIntoChunks(longChapter, maxChunkChars = 2800)

        assertTrue("Expected multiple chunks, got ${chunks.size}", chunks.size >= 2)
        chunks.forEach { chunk ->
            assertTrue("Chunk length ${chunk.length} exceeded 2800", chunk.length <= 2800)
            assertTrue("Chunk should not be blank", chunk.isNotBlank())
        }
        val reconstructed = chunks.joinToString("\n")
        val expectedNormalized = paragraphs.joinToString("\n")
        assertEquals("Reconstructed chunks must not drop a single character", expectedNormalized, reconstructed)
    }

    @Test
    fun `adaptNovelChapterFaithfully offline chunks long chapter and renumbers shots consecutively`() = runTest {
        val generator = LlmScriptGenerator(HttpAdapterSupport(OkHttpClient()))
        val project = DramaProject(
            id = "proj_long_1",
            title = "长夜归途",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "长篇古装悬疑改编",
            visualStyle = "35mm真人电影写实质感",
            aspectRatio = "16:9",
            defaultProviderId = VideoProviderType.LOCAL_DEMO.id
        )
        val characters = listOf(
            CharacterAsset(
                id = "char_lin",
                projectId = project.id,
                name = "林渊",
                roleTag = "主角",
                appearancePrompt = "沉稳冷峻青年",
                wardrobePrompt = "青灰色长袍"
            )
        )
        val scenes = listOf(
            SceneAsset(
                id = "scene_hall",
                projectId = project.id,
                name = "大理寺旧堂",
                environmentPrompt = "古木长案与微弱烛火",
                lightingStyle = "自然冷暖电影光影"
            )
        )

        val paragraphs = (1..22).map { idx ->
            val marker = "第${idx}节线索"
            val speech = if (idx % 3 == 0) "林渊低声道：“$marker 必须查清，绝不能遗漏任何细节。”" else ""
            "$marker：夜雨顺着大理寺旧堂的檐角滑落，林渊翻阅泛黄卷宗，逐行比对当年留下的墨迹与印鉴。$speech" +
                "堂外风声呼啸，廊下灯笼摇曳不定，案头烛影拉长在青砖地面上，空气中弥漫着潮湿的旧纸气息。".repeat(3)
        }
        val longChapter = paragraphs.joinToString("\n\n")
        assertTrue("Expected > 3200 chars, actual=${longChapter.length}", longChapter.length > 3200)

        val bundle = generator.adaptNovelChapterFaithfully(
            config = LlmModelConfig(apiKey = "", baseUrl = ""),
            project = project,
            chapterNumber = 3,
            chapterTitle = "第三章 雨夜旧卷",
            chapterText = longChapter,
            existingCharacters = characters,
            existingScenes = scenes,
            previousChapterSummary = "前两章已发现旧案线索。",
            targetShotCount = 8
        )

        assertFalse(bundle.usedRemoteLlm)
        assertEquals(3, bundle.episode.episodeNumber)
        assertEquals(longChapter.trim(), bundle.episode.sourceNovelText)
        assertTrue("Expected merged shots from all chunks", bundle.shots.size >= 4)
        assertEquals(
            (1..bundle.shots.size).toList(),
            bundle.shots.map { it.shotIndex }
        )
        assertTrue(bundle.shots.all { it.episodeId == bundle.episode.id })
        val combinedShotText = bundle.shots.joinToString("\n") {
            "${it.visualPrompt} ${it.narration} ${it.dialogue}"
        }
        assertTrue("First paragraph content should be preserved", combinedShotText.contains("第1节线索"))
        assertTrue("Last paragraph content should be preserved", combinedShotText.contains("第22节线索"))
    }

    @Test
    fun `promptCompiler injects sanitized deduplicated customNegativePrompt`() {
        val project = DramaProject(
            id = "proj_neg_1",
            title = "风雪故人",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "商战风云",
            visualStyle = "电影级写实质感",
            aspectRatio = "9:16"
        )
        val shot = StoryboardShot(
            id = "shot_neg_1",
            episodeId = "ep_1",
            projectId = project.id,
            shotIndex = 1,
            scale = ShotScale.CU,
            cameraMovement = CameraMovement.PUSH_IN,
            visualPrompt = "男主站在落地窗前凝视雨夜",
            dialogue = "「一切才刚开始。」"
        )

        val compiled = PromptCompiler.compileShotPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = project,
            shot = shot,
            characters = emptyList(),
            scene = null,
            customNegativePrompt = " , 水印,, LOGO， 现代广告牌,  , 过曝高光； 现代广告牌, "
        )

        assertTrue(compiled.prompt.contains("男主站在落地窗前凝视雨夜"))
        assertTrue(compiled.negativePrompt.contains("现代广告牌"))
        assertTrue(compiled.negativePrompt.contains("过曝高光"))
        assertFalse("Must not contain consecutive commas", compiled.negativePrompt.contains(",,"))
        assertFalse("Must not end with trailing comma", compiled.negativePrompt.trim().endsWith(","))

        val tokens = compiled.negativePrompt.split(",").map { it.trim().lowercase() }
        assertEquals("Negative prompt tokens must be deduplicated", tokens.distinct().size, tokens.size)
        assertEquals(1, tokens.count { it == "水印" })
        assertEquals(1, tokens.count { it == "logo" })
        assertEquals(1, tokens.count { it == "现代广告牌" })

        val defaultNegative = PromptCompiler.compileNegativePrompt(project)
        val blankCustomNegative = PromptCompiler.compileNegativePrompt(project, "   ")
        assertEquals(defaultNegative, blankCustomNegative)
    }

    @Test
    fun `videoGenerationCoordinator clamps maxConcurrency between 1 and 3 and detects rate limit errors`() {
        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val configStore = SecureConfigStore(context)
        val httpClient = OkHttpClient()
        val registry = VideoModelAdapterRegistry(
            listOf(LocalDemoVideoAdapter(LocalDramaVideoSynthesizer(), shotsDir))
        )
        val coordinator = VideoGenerationCoordinator(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            httpClient = httpClient,
            shotsDir = shotsDir
        )

        assertEquals(2, coordinator.getMaxConcurrency())

        coordinator.setMaxConcurrency(0)
        assertEquals(1, coordinator.getMaxConcurrency())

        coordinator.setMaxConcurrency(-10)
        assertEquals(1, coordinator.getMaxConcurrency())

        coordinator.setMaxConcurrency(3)
        assertEquals(3, coordinator.getMaxConcurrency())

        coordinator.setMaxConcurrency(99)
        assertEquals(3, coordinator.getMaxConcurrency())

        coordinator.setMaxConcurrency(2)
        assertEquals(2, coordinator.getMaxConcurrency())

        assertTrue(coordinator.isRateLimitOrTransientOverload(AdapterException(429, "Too Many Requests")))
        assertTrue(coordinator.isRateLimitOrTransientOverload(AdapterException(503, "Service Unavailable")))
        assertTrue(coordinator.isRateLimitOrTransientOverload(RuntimeException("Upstream Rate Limit exceeded")))
        assertFalse(coordinator.isRateLimitOrTransientOverload(AdapterException(400, "Bad Request")))
    }

    @Test
    fun `secureConfigStore exports sanitized json without secrets and supports round trip import and concurrency`() = runTest {
        val store = SecureConfigStore(context)

        assertEquals("draft", ProductionProfilePreset.DRAFT_LOW_COST.id)
        assertEquals("cinema", ProductionProfilePreset.CINEMA_PRODUCTION.id)

        // Default concurrency is 2, clamped within 1..3
        assertEquals(2, store.getMaxVideoConcurrency())
        store.saveMaxVideoConcurrency(0)
        assertEquals(1, store.getMaxVideoConcurrency())
        store.saveMaxVideoConcurrency(10)
        assertEquals(3, store.getMaxVideoConcurrency())
        store.saveMaxVideoConcurrency(2)
        assertEquals(2, store.getMaxVideoConcurrency())

        // Populate all 6 engine configs with secret keys
        store.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.KLING,
                enabled = true,
                baseUrl = "https://kling.custom.example.com",
                modelName = "kling-v2-pro-custom",
                apiKey = "SECRET_KLING_AK_12345",
                secondaryKey = "SECRET_KLING_SK_67890"
            )
        )
        store.setActiveDefaultProvider(VideoProviderType.KLING.id)
        store.saveLlmConfig(
            LlmModelConfig(
                providerLabel = "Custom DeepSeek",
                baseUrl = "https://llm.custom.example.com/v1",
                modelName = "deepseek-reasoner",
                apiKey = "SECRET_LLM_KEY_11111",
                temperature = 0.65f
            )
        )
        store.saveImageConfig(
            ImageModelConfig(
                providerType = ImageProviderType.OPENAI_COMPAT,
                baseUrl = "https://img.custom.example.com/v1",
                modelName = "seedream-3.0",
                apiKey = "SECRET_IMG_KEY_22222",
                size = "1024x576"
            )
        )
        store.saveTtsConfig(
            TtsModelConfig(
                providerType = TtsProviderType.MINIMAX_TTS,
                baseUrl = "https://tts.custom.example.com/v1",
                modelName = "speech-02-turbo",
                apiKey = "SECRET_TTS_KEY_33333",
                defaultVoiceId = "zh_male_calm",
                speed = 1.12f
            )
        )
        store.saveLipSyncConfig(
            LipSyncModelConfig(
                providerType = LipSyncProviderType.FAL_LATENTSYNC,
                baseUrl = "https://lipsync.custom.example.com",
                apiKey = "SECRET_LIP_KEY_44444",
                secondaryKey = "SECRET_LIP_SEC_55555"
            )
        )
        store.saveImageHostConfig(
            ImageHostConfig(
                uploadUrl = "https://host.custom.example.com/upload",
                apiKey = "SECRET_HOST_KEY_66666",
                mode = ImageHostMode.CUSTOM_MULTIPART
            )
        )
        store.saveMaxVideoConcurrency(3)

        // 1) Sanitized export must strip every apiKey and secondaryKey
        val sanitizedJson = store.exportSanitizedConfigJson(includeSecrets = false)
        assertFalse(sanitizedJson.contains("SECRET_KLING_AK_12345"))
        assertFalse(sanitizedJson.contains("SECRET_KLING_SK_67890"))
        assertFalse(sanitizedJson.contains("SECRET_LLM_KEY_11111"))
        assertFalse(sanitizedJson.contains("SECRET_IMG_KEY_22222"))
        assertFalse(sanitizedJson.contains("SECRET_TTS_KEY_33333"))
        assertFalse(sanitizedJson.contains("SECRET_LIP_KEY_44444"))
        assertFalse(sanitizedJson.contains("SECRET_LIP_SEC_55555"))
        assertFalse(sanitizedJson.contains("SECRET_HOST_KEY_66666"))
        assertTrue(sanitizedJson.contains("kling-v2-pro-custom"))
        assertTrue(sanitizedJson.contains("deepseek-reasoner"))
        assertTrue(sanitizedJson.contains("seedream-3.0"))
        assertTrue(sanitizedJson.contains("speech-02-turbo"))
        assertTrue(sanitizedJson.contains("https://host.custom.example.com/upload"))

        // 2) Mutate current store values, then import sanitized JSON back
        store.saveLlmConfig(
            LlmModelConfig(
                baseUrl = "https://llm.custom.example.com/v1",
                modelName = "temp-overwritten",
                apiKey = "LOCAL_KEPT_KEY"
            )
        )
        store.saveMaxVideoConcurrency(1)

        val importResult = store.importConfigJson(sanitizedJson)
        assertTrue("Import should succeed: ${importResult.exceptionOrNull()}", importResult.isSuccess)
        assertTrue("Expected multiple updated sections", importResult.getOrThrow() >= 6)

        assertEquals("deepseek-reasoner", store.getLlmConfig().modelName)
        assertEquals("LOCAL_KEPT_KEY", store.getLlmConfig().apiKey)
        assertEquals("kling-v2-pro-custom", store.getProviderConfig(VideoProviderType.KLING.id).modelName)
        assertEquals("seedream-3.0", store.getImageConfig().modelName)
        assertEquals("speech-02-turbo", store.getTtsConfig().modelName)
        assertEquals(LipSyncProviderType.FAL_LATENTSYNC, store.getLipSyncConfig().providerType)
        assertEquals("https://host.custom.example.com/upload", store.getImageHostConfig().uploadUrl)
        assertEquals(3, store.getMaxVideoConcurrency())

        // 3) Invalid JSON must fail cleanly
        assertTrue(store.importConfigJson("").isFailure)
        assertTrue(store.importConfigJson("{not-valid-json").isFailure)
        assertTrue(store.importConfigJson("""{"unrelated":"value"}""").isFailure)
    }

    @Test
    fun `config import never pairs a stored secret with a different endpoint`() = runTest {
        val store = SecureConfigStore(context)
        store.saveLlmConfig(
            LlmModelConfig(
                baseUrl = "https://llm.service-a.example.com/v1",
                modelName = "model-a",
                apiKey = "SECRET_FOR_SERVICE_A"
            )
        )
        store.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.KLING,
                enabled = true,
                baseUrl = "https://kling.service-a.example.com",
                modelName = "kling-a",
                apiKey = "KLING_KEY_FOR_SERVICE_A",
                secondaryKey = "KLING_SECRET_FOR_SERVICE_A"
            )
        )
        store.saveImageHostConfig(
            ImageHostConfig(
                uploadUrl = "https://host.service-a.example.com/upload",
                apiKey = "HOST_KEY_FOR_SERVICE_A",
                mode = ImageHostMode.CUSTOM_MULTIPART
            )
        )

        val importedEndpointJson = """
            {
              "llmConfig": {
                "providerLabel": "Service B",
                "baseUrl": "https://llm.service-b.example.com/v1",
                "modelName": "model-b",
                "apiKey": "",
                "temperature": 0.5
              },
              "videoConfigs": [
                {
                  "providerType": "KLING",
                  "enabled": true,
                  "baseUrl": "https://kling.service-b.example.com",
                  "modelName": "kling-b",
                  "apiKey": "",
                  "secondaryKey": ""
                }
              ],
              "imageHostConfig": {
                "uploadUrl": "https://host.service-b.example.com/upload",
                "apiKey": "",
                "mode": "CUSTOM_MULTIPART"
              }
            }
        """.trimIndent()

        val importResult = store.importConfigJson(importedEndpointJson)
        assertTrue("Import should succeed: ${importResult.exceptionOrNull()}", importResult.isSuccess)

        // Endpoint changed -> stored secrets must not follow the imported endpoint.
        assertEquals("https://llm.service-b.example.com/v1", store.getLlmConfig().baseUrl)
        assertEquals("", store.getLlmConfig().apiKey)
        val video = store.getProviderConfig(VideoProviderType.KLING.id)
        assertEquals("https://kling.service-b.example.com", video.baseUrl)
        assertEquals("", video.apiKey)
        assertEquals("", video.secondaryKey)
        assertEquals("https://host.service-b.example.com/upload", store.getImageHostConfig().uploadUrl)
        assertEquals("", store.getImageHostConfig().apiKey)

        // Same endpoint (only path casing / trailing slash differ) -> secrets stay usable.
        val sameEndpointJson = """
            {
              "llmConfig": {
                "providerLabel": "Service B",
                "baseUrl": "https://LLM.service-b.example.com/v1/",
                "modelName": "model-b2",
                "apiKey": "",
                "temperature": 0.5
              }
            }
        """.trimIndent()
        store.saveLlmConfig(
            LlmModelConfig(
                baseUrl = "https://llm.service-b.example.com/v1",
                modelName = "model-b",
                apiKey = "SECRET_FOR_SERVICE_B"
            )
        )
        assertTrue(store.importConfigJson(sameEndpointJson).isSuccess)
        assertEquals("model-b2", store.getLlmConfig().modelName)
        assertEquals("SECRET_FOR_SERVICE_B", store.getLlmConfig().apiKey)

        // An explicit secret in the import file always wins.
        val explicitSecretJson = """
            {
              "llmConfig": {
                "providerLabel": "Service C",
                "baseUrl": "https://llm.service-c.example.com/v1",
                "modelName": "model-c",
                "apiKey": "EXPLICIT_IMPORTED_SECRET",
                "temperature": 0.5
              }
            }
        """.trimIndent()
        assertTrue(store.importConfigJson(explicitSecretJson).isSuccess)
        assertEquals("EXPLICIT_IMPORTED_SECRET", store.getLlmConfig().apiKey)
    }
}
