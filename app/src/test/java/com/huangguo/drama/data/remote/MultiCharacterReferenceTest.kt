package com.huangguo.drama.data.remote

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import com.huangguo.drama.testutil.mp4HeaderFixture
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class MultiCharacterReferenceTest {

    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var server: MockWebServer
    private lateinit var httpClient: OkHttpClient
    private lateinit var support: HttpAdapterSupport

    private val json = Json { ignoreUnknownKeys = true }

    private val sampleProject = DramaProject(
        id = "proj_mc",
        title = "双雄对决",
        genre = DramaGenre.DOMINEERING_CEO,
        logline = "豪门双雄雨夜正面对峙",
        visualStyle = "电影级写实光影，冷青与暖金高对比",
        aspectRatio = "9:16",
        defaultProviderId = "kling"
    )

    private val charA = CharacterAsset(
        id = "char_a",
        projectId = "proj_mc",
        name = "陆沉舟",
        roleTag = "男主",
        appearancePrompt = "剑眉星目，短黑微湿碎发，下颌线锋利",
        wardrobePrompt = "黑色高定双排扣风衣",
        referenceImageUrl = "https://cdn.example.com/chars/lu.jpg",
        outfitState = "雨夜湿透敞开风衣，袖口沾泥"
    )

    private val charB = CharacterAsset(
        id = "char_b",
        projectId = "proj_mc",
        name = "苏晚晴",
        roleTag = "女主",
        appearancePrompt = "清冷鹅蛋脸，高马尾，眼神锐利",
        wardrobePrompt = "酒红色丝绒礼服",
        referenceImageUrl = "https://cdn.example.com/chars/su.jpg",
        outfitState = "外披黑色羊绒披肩，左手持金色请柬"
    )

    private val charC = CharacterAsset(
        id = "char_c",
        projectId = "proj_mc",
        name = "沈砚",
        roleTag = "反派",
        appearancePrompt = "金丝眼镜，阴鸷微笑，背头",
        wardrobePrompt = "炭灰色条纹三件套西装",
        referenceImageUrl = "https://cdn.example.com/chars/shen.jpg",
        outfitState = "领带微松"
    )

    private val sampleScene = SceneAsset(
        id = "scene_mc",
        projectId = "proj_mc",
        name = "暴雨天穹大厦门口",
        environmentPrompt = "倾盆大雨拍打大理石台阶，玻璃幕墙倒映霓虹",
        lightingStyle = "霓虹冷青与暖金强对比",
        referenceImageUrl = "https://cdn.example.com/scenes/plaza.jpg"
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        server = MockWebServer()
        server.start()
        httpClient = OkHttpClient()
        support = HttpAdapterSupport(httpClient)
    }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
    }

    // -------------------------------------------------------------------------
    // 1. PromptCompiler multi-character identity lock tests
    // -------------------------------------------------------------------------

    @Test
    fun `promptCompiler injects numbered multi-character identity lock for two or more characters`() {
        val shot = StoryboardShot(
            id = "shot_mc_1",
            episodeId = "ep_1",
            projectId = "proj_mc",
            shotIndex = 1,
            scale = ShotScale.MS,
            cameraMovement = CameraMovement.ORBIT,
            characterIds = listOf("char_b", "char_a"),
            visualPrompt = "两人在暴雨台阶上针锋相对，眼神交锋",
            dialogue = "今晚谁也别想离开。",
            emotionMood = "剑拔弩张",
            durationSeconds = 5,
            sceneId = "scene_mc"
        )

        val prompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.KLING,
            project = sampleProject,
            shot = shot,
            characters = listOf(charA, charB, charC),
            scene = sampleScene
        )

        assertTrue(prompt.contains("【多角色同框身份锁定】"))
        assertTrue(prompt.contains("禁止串脸"))
        assertTrue(prompt.contains("1. 苏晚晴"))
        assertTrue(prompt.contains("2. 陆沉舟"))
        assertTrue(prompt.indexOf("1. 苏晚晴") < prompt.indexOf("2. 陆沉舟"))
        assertTrue(prompt.contains("外披黑色羊绒披肩，左手持金色请柬"))
        assertTrue(prompt.contains("雨夜湿透敞开风衣，袖口沾泥"))
        assertTrue(prompt.contains("酒红色丝绒礼服"))
        assertTrue(prompt.contains("黑色高定双排扣风衣"))
        assertFalse(prompt.contains("沈砚"))

        val runwayPrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.RUNWAY,
            project = sampleProject,
            shot = shot,
            characters = listOf(charA, charB),
            scene = sampleScene
        )
        assertTrue(runwayPrompt.contains("Multi-Character Identity Lock"))
        assertTrue(runwayPrompt.contains("no face swapping or feature blending"))
        assertTrue(runwayPrompt.contains("1. 苏晚晴"))
        assertTrue(runwayPrompt.contains("2. 陆沉舟"))
    }

    @Test
    fun `promptCompiler keeps single-character and zero-character output backward compatible`() {
        val singleCharShot = StoryboardShot(
            id = "shot_single",
            episodeId = "ep_1",
            projectId = "proj_mc",
            shotIndex = 1,
            characterIds = listOf("char_a"),
            visualPrompt = "陆沉舟独自撑伞走上台阶",
            dialogue = "开始吧。"
        )
        val singlePrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = sampleProject,
            shot = singleCharShot,
            characters = listOf(charA, charB),
            scene = sampleScene
        )
        assertFalse(singlePrompt.contains("【多角色同框身份锁定】"))
        assertTrue(singlePrompt.contains("【角色一致性锁定】"))
        assertTrue(singlePrompt.contains("陆沉舟"))
        assertFalse(singlePrompt.contains("苏晚晴"))

        val noCharShot = singleCharShot.copy(id = "shot_none", characterIds = emptyList())
        val noCharPrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = sampleProject,
            shot = noCharShot,
            characters = emptyList(),
            scene = sampleScene
        )
        assertFalse(noCharPrompt.contains("【多角色同框身份锁定】"))
        assertTrue(noCharPrompt.contains("保持画面主体形象与前后镜头连贯一致"))
    }

    // -------------------------------------------------------------------------
    // 2. KlingVideoAdapter multi-image2video tests
    // -------------------------------------------------------------------------

    @Test
    fun `kling adapter uses multi-image2video endpoint with image_list and pollEndpointHint when 2+ references provided`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"code":0,"message":"success","data":{"task_id":"kling_multi_99","task_status":"submitted"}}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"code":0,"data":{"task_id":"kling_multi_99","task_status":"succeed","task_result":{"videos":[{"url":"https://kling.example.com/multi.mp4"}]}}}"""
            )
        )

        val adapter = KlingVideoAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.KLING,
            baseUrl = server.url("").toString(),
            apiKey = "ak_kling",
            secondaryKey = "sk_kling"
        )
        val req = VideoGenerationRequest(
            shotId = "s_kling_mc",
            prompt = "双角色雨夜对峙",
            aspectRatio = "9:16",
            durationSeconds = 5,
            firstFrameUrl = "https://cdn.example.com/keyframes/kf1.jpg",
            referenceImageUrls = listOf(
                "https://cdn.example.com/chars/lu.jpg",
                "https://cdn.example.com/chars/su.jpg",
                "https://cdn.example.com/chars/lu.jpg" // duplicate
            )
        )

        val sub = adapter.submitTask(cfg, req)
        assertEquals("kling_multi_99", sub.taskId)
        assertTrue(sub.pollEndpointHint.endsWith("/v1/videos/multi-image2video/kling_multi_99"))

        val submitReq = server.takeRequest()
        assertEquals("/v1/videos/multi-image2video", submitReq.path)
        val bodyJson = json.parseToJsonElement(submitReq.body.readUtf8()).jsonObject
        assertNull(bodyJson["image"])
        assertNull(bodyJson["image_tail"])
        val imageList = bodyJson["image_list"]!!.jsonArray
        assertEquals(3, imageList.size)
        assertEquals("https://cdn.example.com/chars/lu.jpg", imageList[0].jsonObject["image"]!!.jsonPrimitive.content)
        assertEquals("https://cdn.example.com/chars/su.jpg", imageList[1].jsonObject["image"]!!.jsonPrimitive.content)
        assertEquals("https://cdn.example.com/keyframes/kf1.jpg", imageList[2].jsonObject["image"]!!.jsonPrimitive.content)

        val status = adapter.pollStatus(cfg, sub)
        assertEquals(RemoteTaskPhase.SUCCEEDED, status.phase)
        assertEquals("https://kling.example.com/multi.mp4", status.videoUrl)

        val pollReq = server.takeRequest()
        assertEquals("/v1/videos/multi-image2video/kling_multi_99", pollReq.path)
    }

    @Test
    fun `kling adapter caps multi-image2video image_list at 4 and keeps single-image i2v behavior unchanged`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"code":0,"data":{"task_id":"kling_cap4"}}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"code":0,"data":{"task_id":"kling_single_i2v"}}"""
            )
        )

        val adapter = KlingVideoAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.KLING,
            baseUrl = server.url("").toString(),
            apiKey = "ak_kling",
            secondaryKey = "sk_kling"
        )

        // 5 reference URLs -> capped at 4
        adapter.submitTask(
            cfg,
            VideoGenerationRequest(
                shotId = "s_cap4",
                prompt = "群像对决",
                firstFrameUrl = "https://cdn.example.com/kf.jpg",
                referenceImageUrls = listOf(
                    "https://cdn.example.com/1.jpg",
                    "https://cdn.example.com/2.jpg",
                    "https://cdn.example.com/3.jpg",
                    "https://cdn.example.com/4.jpg",
                    "https://cdn.example.com/5.jpg"
                )
            )
        )
        val capReq = server.takeRequest()
        assertEquals("/v1/videos/multi-image2video", capReq.path)
        val capBody = json.parseToJsonElement(capReq.body.readUtf8()).jsonObject
        val capList = capBody["image_list"]!!.jsonArray
        assertEquals(4, capList.size)
        assertEquals("https://cdn.example.com/kf.jpg", capList[3].jsonObject["image"]!!.jsonPrimitive.content)

        // 1 reference URL + firstFrameUrl -> standard image2video
        val singleSub = adapter.submitTask(
            cfg,
            VideoGenerationRequest(
                shotId = "s_i2v",
                prompt = "单角色特写",
                firstFrameUrl = "https://cdn.example.com/chars/lu.jpg",
                lastFrameUrl = "https://cdn.example.com/chars/lu_end.jpg",
                referenceImageUrls = listOf("https://cdn.example.com/chars/lu.jpg")
            )
        )
        assertTrue(singleSub.pollEndpointHint.endsWith("/v1/videos/image2video/kling_single_i2v"))
        val i2vReq = server.takeRequest()
        assertEquals("/v1/videos/image2video", i2vReq.path)
        val i2vBody = json.parseToJsonElement(i2vReq.body.readUtf8()).jsonObject
        assertNull(i2vBody["image_list"])
        assertEquals("https://cdn.example.com/chars/lu.jpg", i2vBody["image"]!!.jsonPrimitive.content)
        assertEquals("https://cdn.example.com/chars/lu_end.jpg", i2vBody["image_tail"]!!.jsonPrimitive.content)
    }

    // -------------------------------------------------------------------------
    // 3. VolcengineSeedanceAdapter reference_image tests
    // -------------------------------------------------------------------------

    @Test
    fun `seedance adapter appends deduplicated reference_image items excluding first and last frame up to 4`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"cgt-mc-1"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"cgt-empty-ref"}"""))

        val adapter = VolcengineSeedanceAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.SEEDANCE,
            baseUrl = server.url("/api/v3").toString(),
            apiKey = "volc_key"
        )

        // When firstFrameUrl is blank, deduplicated reference_image items are appended up to 4 (filtering local paths)
        val req = VideoGenerationRequest(
            shotId = "s_seed_mc",
            prompt = "多角色对峙",
            firstFrameUrl = "",
            lastFrameUrl = "",
            referenceImageUrls = listOf(
                "/data/user/0/local_skip.jpg",            // local path -> skip
                "https://cdn.example.com/chars/su.jpg",   // ref 1
                "https://cdn.example.com/chars/shen.jpg", // ref 2
                "https://cdn.example.com/chars/su.jpg",   // duplicate -> skip
                "https://cdn.example.com/scenes/s1.jpg",  // ref 3
                "https://cdn.example.com/scenes/s2.jpg",  // ref 4
                "https://cdn.example.com/scenes/s3.jpg"   // exceeds 4 -> skip
            )
        )

        adapter.submitTask(cfg, req)
        val recorded = server.takeRequest()
        assertEquals("/api/v3/contents/generations/tasks", recorded.path)
        val contentArr = json.parseToJsonElement(recorded.body.readUtf8())
            .jsonObject["content"]!!.jsonArray

        // 1 text + 4 reference_image = 5
        assertEquals(5, contentArr.size)
        assertEquals("text", contentArr[0].jsonObject["type"]!!.jsonPrimitive.content)

        val refItems = contentArr.drop(1).map { item ->
            val obj = item.jsonObject
            assertEquals("image_url", obj["type"]!!.jsonPrimitive.content)
            assertEquals("reference_image", obj["role"]!!.jsonPrimitive.content)
            obj["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content
        }
        assertEquals(
            listOf(
                "https://cdn.example.com/chars/su.jpg",
                "https://cdn.example.com/chars/shen.jpg",
                "https://cdn.example.com/scenes/s1.jpg",
                "https://cdn.example.com/scenes/s2.jpg"
            ),
            refItems
        )

        // When firstFrameUrl is set alongside referenceImageUrls, Seedance emits first_frame only (never mixes mutually exclusive roles)
        adapter.submitTask(
            cfg,
            VideoGenerationRequest(
                shotId = "s_seed_first_only",
                prompt = "单帧",
                firstFrameUrl = "https://cdn.example.com/chars/lu.jpg",
                referenceImageUrls = listOf("https://cdn.example.com/chars/su.jpg")
            )
        )
        val emptyReq = server.takeRequest()
        val emptyContent = json.parseToJsonElement(emptyReq.body.readUtf8())
            .jsonObject["content"]!!.jsonArray
        assertEquals(2, emptyContent.size)
        assertEquals("first_frame", emptyContent[1].jsonObject["role"]!!.jsonPrimitive.content)
        assertTrue(emptyContent.none { it.jsonObject["role"]?.jsonPrimitive?.content == "reference_image" })
    }

    // -------------------------------------------------------------------------
    // 4. VideoGenerationCoordinator collection & forwarding tests
    // -------------------------------------------------------------------------

    @Test
    fun `coordinator collects character-first and scene reference urls and forwards them to kling multi-image2video`() = runTest {
        val dao = db.dramaDao()
        val configStore = SecureConfigStore(context)
        val shotsDir = File(context.cacheDir, "test_mc_shots_kling").apply { mkdirs() }
        val registry = VideoModelAdapterRegistry(
            listOf(
                VolcengineSeedanceAdapter(support),
                KlingVideoAdapter(support),
                LocalDemoVideoAdapter(LocalDramaVideoSynthesizer(), shotsDir)
            )
        )

        configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.KLING,
                baseUrl = server.url("").toString(),
                modelName = "kling-v2-master",
                apiKey = "ak_coord",
                secondaryKey = "sk_coord",
                pollIntervalMs = 50L
            )
        )

        val ep = Episode("ep_mc", sampleProject.id, 1, "第1集", "双雄雨夜对峙")
        val shot = StoryboardShot(
            id = "shot_coord_mc",
            episodeId = ep.id,
            projectId = sampleProject.id,
            shotIndex = 1,
            scale = ShotScale.MS,
            cameraMovement = CameraMovement.ORBIT,
            characterIds = listOf(charA.id, charB.id),
            sceneId = sampleScene.id,
            visualPrompt = "陆沉舟与苏晚晴在暴雨台阶对峙",
            dialogue = "把合同交出来。",
            providerId = "kling"
        )

        dao.upsertProject(sampleProject.toEntity())
        dao.upsertCharacter(charA.toEntity())
        dao.upsertCharacter(charB.toEntity())
        dao.upsertCharacter(charC.toEntity())
        dao.upsertScene(sampleScene.toEntity())
        dao.upsertEpisode(ep.toEntity())
        dao.upsertShot(shot.toEntity())

        val videoUrl = server.url("/files/mc_kling.mp4").toString()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"code":0,"data":{"task_id":"kling_coord_1","task_status":"submitted"}}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"code":0,"data":{"task_id":"kling_coord_1","task_status":"succeed","task_result":{"videos":[{"url":"$videoUrl"}]}}}"""
            )
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(mp4HeaderFixture())))

        val coordinator = VideoGenerationCoordinator(dao, configStore, registry, httpClient, shotsDir)
        val result = coordinator.generateShot(shot.id)
        assertTrue("Expected successful Kling generation, got ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals(ShotStatus.COMPLETED, result.getOrThrow().status)

        val submitReq = server.takeRequest()
        assertEquals("/v1/videos/multi-image2video", submitReq.path)
        val submitJson = json.parseToJsonElement(submitReq.body.readUtf8()).jsonObject
        val promptText = submitJson["prompt"]!!.jsonPrimitive.content
        assertTrue(promptText.contains("【多角色同框身份锁定】"))

        val imageList = submitJson["image_list"]!!.jsonArray.map {
            it.jsonObject["image"]!!.jsonPrimitive.content
        }
        assertEquals(
            listOf(
                "https://cdn.example.com/chars/lu.jpg",
                "https://cdn.example.com/chars/su.jpg",
                "https://cdn.example.com/scenes/plaza.jpg"
            ),
            imageList
        )

        val pollReq = server.takeRequest()
        assertEquals("/v1/videos/multi-image2video/kling_coord_1", pollReq.path)
    }

    @Test
    fun `coordinator silently uploads local character reference image and ignores upload failures without blocking`() = runTest {
        val dao = db.dramaDao()
        val configStore = SecureConfigStore(context)
        val shotsDir = File(context.cacheDir, "test_mc_shots_upload").apply { mkdirs() }
        val tempRefDir = File(context.cacheDir, "test_local_refs").apply { mkdirs() }
        val localCharFile1 = File(tempRefDir, "char_local_1.png").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val localCharFile2 = File(tempRefDir, "char_local_2.png").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }

        configStore.saveImageHostConfig(
            ImageHostConfig(
                mode = ImageHostMode.LITTERBOX_FREE,
                uploadUrl = server.url("/upload").toString()
            )
        )
        configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                baseUrl = server.url("/api/v3").toString(),
                apiKey = "volc_key",
                pollIntervalMs = 50L
            )
        )

        val localChar1 = charA.copy(id = "char_loc_1", referenceImageUrl = localCharFile1.absolutePath)
        val localChar2 = charB.copy(id = "char_loc_2", referenceImageUrl = localCharFile2.absolutePath)
        val ep = Episode("ep_up", sampleProject.id, 1, "第1集", "上传测试")
        val shot = StoryboardShot(
            id = "shot_coord_upload",
            episodeId = ep.id,
            projectId = sampleProject.id,
            shotIndex = 1,
            characterIds = listOf(localChar1.id, localChar2.id),
            sceneId = sampleScene.id,
            visualPrompt = "两人并肩走出雨幕",
            dialogue = "走吧。",
            providerId = "seedance"
        )

        dao.upsertProject(sampleProject.toEntity())
        dao.upsertCharacter(localChar1.toEntity())
        dao.upsertCharacter(localChar2.toEntity())
        dao.upsertScene(sampleScene.toEntity())
        dao.upsertEpisode(ep.toEntity())
        dao.upsertShot(shot.toEntity())

        val videoUrl = server.url("/files/seed_up.mp4").toString()
        // 1st local upload succeeds
        server.enqueue(MockResponse().setResponseCode(200).setBody("https://litter.catbox.moe/char1.png"))
        // 2nd local upload fails with HTTP 500 -> should be silently ignored
        server.enqueue(MockResponse().setResponseCode(500).setBody("upload service unavailable"))
        // Seedance submit + poll + video download
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"cgt_upload_1"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"cgt_upload_1","status":"succeeded","content":{"video_url":"$videoUrl"}}"""
            )
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(mp4HeaderFixture())))

        val registry = VideoModelAdapterRegistry(
            listOf(
                VolcengineSeedanceAdapter(support),
                KlingVideoAdapter(support),
                LocalDemoVideoAdapter(LocalDramaVideoSynthesizer(), shotsDir)
            )
        )
        val coordinator = VideoGenerationCoordinator(
            dao = dao,
            configStore = configStore,
            adapterRegistry = registry,
            httpClient = httpClient,
            shotsDir = shotsDir,
            imageHostUploader = ImageHostUploader(httpClient)
        )

        val result = coordinator.generateShot(shot.id)
        assertTrue("Expected successful Seedance generation, got ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals(ShotStatus.COMPLETED, result.getOrThrow().status)

        val upReq1 = server.takeRequest()
        assertEquals("/upload", upReq1.path)
        val upReq2 = server.takeRequest()
        assertEquals("/upload", upReq2.path)

        val seedReq = server.takeRequest()
        assertEquals("/api/v3/contents/generations/tasks", seedReq.path)
        val contentArr = json.parseToJsonElement(seedReq.body.readUtf8())
            .jsonObject["content"]!!.jsonArray

        // P0-B1: Coordinator no longer hijacks character portrait as first_frame; both uploaded char1 and scene go to reference_image
        val allImageUrls = contentArr
            .filter { it.jsonObject["type"]?.jsonPrimitive?.content == "image_url" }
            .map { it.jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content }
        assertTrue(allImageUrls.contains("https://litter.catbox.moe/char1.png"))
        assertTrue(allImageUrls.contains("https://cdn.example.com/scenes/plaza.jpg"))
    }

    @Test
    fun `kling adapter preserves single reference image, lastFrame fallback, and over 5s duration`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"code":0,"data":{"task_id":"kling_1ref_only"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"code":0,"data":{"task_id":"kling_1ref_plus_first"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"code":0,"data":{"task_id":"kling_last_plus_ref"}}"""))

        val adapter = KlingVideoAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.KLING,
            baseUrl = server.url("").toString(),
            apiKey = "ak_kling",
            secondaryKey = "sk_kling"
        )

        // Single reference without firstFrameUrl -> image2video using ref, duration 6s -> "10"
        adapter.submitTask(
            cfg,
            VideoGenerationRequest(
                shotId = "s_1ref",
                prompt = "单参考图镜头",
                durationSeconds = 6,
                referenceImageUrls = listOf("https://cdn.example.com/chars/lu.jpg")
            )
        )
        val req1 = server.takeRequest()
        assertEquals("/v1/videos/image2video", req1.path)
        val body1 = json.parseToJsonElement(req1.body.readUtf8()).jsonObject
        assertEquals("https://cdn.example.com/chars/lu.jpg", body1["image"]!!.jsonPrimitive.content)
        assertEquals("10", body1["duration"]!!.jsonPrimitive.content)

        // Single reference + distinct firstFrameUrl -> multi-image2video with both, duration 5s -> "5"
        adapter.submitTask(
            cfg,
            VideoGenerationRequest(
                shotId = "s_1ref_kf",
                prompt = "单参考图加首帧",
                durationSeconds = 5,
                firstFrameUrl = "https://cdn.example.com/kf.jpg",
                referenceImageUrls = listOf("https://cdn.example.com/chars/lu.jpg")
            )
        )
        val req2 = server.takeRequest()
        assertEquals("/v1/videos/multi-image2video", req2.path)
        val body2 = json.parseToJsonElement(req2.body.readUtf8()).jsonObject
        val list2 = body2["image_list"]!!.jsonArray
        assertEquals(2, list2.size)
        assertEquals("https://cdn.example.com/chars/lu.jpg", list2[0].jsonObject["image"]!!.jsonPrimitive.content)
        assertEquals("https://cdn.example.com/kf.jpg", list2[1].jsonObject["image"]!!.jsonPrimitive.content)
        assertEquals("5", body2["duration"]!!.jsonPrimitive.content)

        // lastFrameUrl without firstFrameUrl + referenceImageUrls -> image2video keeps top ref as image + image_tail
        adapter.submitTask(
            cfg,
            VideoGenerationRequest(
                shotId = "s_last_ref",
                prompt = "尾帧加参考图",
                lastFrameUrl = "https://cdn.example.com/end.jpg",
                referenceImageUrls = listOf("https://cdn.example.com/chars/lu.jpg")
            )
        )
        val req3 = server.takeRequest()
        assertEquals("/v1/videos/image2video", req3.path)
        val body3 = json.parseToJsonElement(req3.body.readUtf8()).jsonObject
        assertEquals("https://cdn.example.com/chars/lu.jpg", body3["image"]!!.jsonPrimitive.content)
        assertEquals("https://cdn.example.com/end.jpg", body3["image_tail"]!!.jsonPrimitive.content)
    }

    @Test
    fun `seedance adapter keeps reference_image when lastFrameUrl is set without firstFrameUrl`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"cgt_last_only_ref"}"""))

        val adapter = VolcengineSeedanceAdapter(support)
        val cfg = VideoModelConfig(
            providerType = VideoProviderType.SEEDANCE,
            baseUrl = server.url("/api/v3").toString(),
            apiKey = "volc_key"
        )
        adapter.submitTask(
            cfg,
            VideoGenerationRequest(
                shotId = "s_seed_last_only",
                prompt = "保留参考图",
                firstFrameUrl = "",
                lastFrameUrl = "https://cdn.example.com/end.jpg",
                referenceImageUrls = listOf(
                    "https://cdn.example.com/chars/lu.jpg",
                    "https://cdn.example.com/chars/su.jpg"
                )
            )
        )
        val req = server.takeRequest()
        val contentArr = json.parseToJsonElement(req.body.readUtf8()).jsonObject["content"]!!.jsonArray
        val roles = contentArr.drop(1).map { it.jsonObject["role"]!!.jsonPrimitive.content }
        assertEquals(listOf("reference_image", "reference_image"), roles)
    }
}
