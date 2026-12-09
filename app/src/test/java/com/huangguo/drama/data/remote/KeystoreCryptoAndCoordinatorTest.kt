package com.huangguo.drama.data.remote

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.AndroidKeystoreCipher
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class KeystoreCryptoAndCoordinatorTest {

    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
    }

    @Test
    fun `cipher round trip preserves secret api key`() {
        val cipher = AndroidKeystoreCipher()
        val secret = "sk-volcengine-9988776655"
        val enc = cipher.encrypt(secret)
        assertTrue(enc.isNotBlank())
        assertEquals(secret, cipher.decrypt(enc))
    }

    @Test
    fun `coordinator injects character consistency and downloads remote video clip`() = runTest {
        val dao = db.dramaDao()
        val configStore = SecureConfigStore(context)
        val shotsDir = File(context.cacheDir, "test_shots").apply { mkdirs() }
        val httpClient = OkHttpClient()
        val support = HttpAdapterSupport(httpClient)
        val registry = VideoModelAdapterRegistry(
            listOf(
                VolcengineSeedanceAdapter(support),
                KlingVideoAdapter(support),
                MiniMaxHailuoAdapter(support),
                DashScopeWanxAdapter(support),
                RunwayVideoAdapter(support),
                CustomRestVideoAdapter(support),
                LocalDemoVideoAdapter(LocalDramaVideoSynthesizer(), shotsDir)
            )
        )

        configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                baseUrl = server.url("/api/v3").toString(),
                modelName = "doubao-seedance-test",
                apiKey = "test_api_key",
                pollIntervalMs = 50L
            )
        )

        val proj = DramaProject(id = "p_test", title = "测试短剧", genre = DramaGenre.AI_COMIC, logline = "逆袭", defaultProviderId = "seedance")
        val ch = CharacterAsset("c1", "p_test", "林渊", "男主", "银发冷峻青年", "黑金立领风衣")
        val ep = Episode("e1", "p_test", 1, "第1集", "开篇")
        val shot = StoryboardShot(
            id = "sh1",
            episodeId = "e1",
            projectId = "p_test",
            shotIndex = 1,
            scale = ShotScale.CU,
            cameraMovement = CameraMovement.PUSH_IN,
            characterIds = listOf("c1"),
            visualPrompt = "站在雨夜霓虹塔顶",
            dialogue = "「现在轮到我。」",
            providerId = "seedance"
        )
        dao.upsertProject(proj.toEntity())
        dao.upsertCharacter(ch.toEntity())
        dao.upsertEpisode(ep.toEntity())
        dao.upsertShot(shot.toEntity())

        val coordinator = VideoGenerationCoordinator(dao, configStore, registry, httpClient, shotsDir)
        val composed = coordinator.composeConsistencyPrompt(proj, shot, listOf(ch))
        assertTrue(composed.contains("银发冷峻青年"))
        assertTrue(composed.contains("黑金立领风衣"))
        assertTrue(composed.contains("推进特写"))

        val videoDownloadUrl = server.url("/files/clip.mp4").toString()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"task_seed_1"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"task_seed_1","status":"processing"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"task_seed_1","status":"succeeded","content":{"video_url":"$videoDownloadUrl"}}"""
            )
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("FAKE_MP4_BYTES_0001"))

        val res = coordinator.generateShot("sh1")
        assertTrue(res.isSuccess)
        val updated = res.getOrThrow()
        assertEquals(ShotStatus.COMPLETED, updated.status)
        assertTrue(File(updated.localVideoPath).exists())
        assertEquals("FAKE_MP4_BYTES_0001", File(updated.localVideoPath).readText())
    }

    @Test
    fun `coordinator fails with clear message when succeeded task has empty videoUrl`() = runTest {
        val dao = db.dramaDao()
        val configStore = SecureConfigStore(context)
        val shotsDir = File(context.cacheDir, "test_shots_empty_url").apply { mkdirs() }
        val httpClient = OkHttpClient()
        val support = HttpAdapterSupport(httpClient)
        val registry = VideoModelAdapterRegistry(
            listOf(
                VolcengineSeedanceAdapter(support),
                KlingVideoAdapter(support),
                MiniMaxHailuoAdapter(support),
                DashScopeWanxAdapter(support),
                RunwayVideoAdapter(support),
                CustomRestVideoAdapter(support),
                LocalDemoVideoAdapter(LocalDramaVideoSynthesizer(), shotsDir)
            )
        )
        configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                baseUrl = server.url("/api/v3").toString(),
                modelName = "doubao-seedance-test",
                apiKey = "test_api_key",
                pollIntervalMs = 50L
            )
        )
        val proj = DramaProject(id = "p_empty", title = "空URL测试", genre = DramaGenre.AI_COMIC, logline = "测试", defaultProviderId = "seedance")
        val ep = Episode("e_empty", "p_empty", 1, "第1集", "开篇")
        val shot = StoryboardShot(
            id = "sh_empty",
            episodeId = "e_empty",
            projectId = "p_empty",
            shotIndex = 1,
            visualPrompt = "测试镜头",
            dialogue = "空URL测试台词",
            providerId = "seedance"
        )
        dao.upsertProject(proj.toEntity())
        dao.upsertEpisode(ep.toEntity())
        dao.upsertShot(shot.toEntity())

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"task_no_url"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"task_no_url","status":"succeeded","content":{}}"""))

        val coordinator = VideoGenerationCoordinator(dao, configStore, registry, httpClient, shotsDir)
        val res = coordinator.generateShot("sh_empty")
        assertTrue(res.isFailure)
        val persisted = dao.getShot("sh_empty")!!
        assertEquals(ShotStatus.FAILED.name, persisted.statusName)
        assertTrue(persisted.errorMessage.contains("未返回视频下载地址"))
    }

    @Test
    fun `coordinator restores DRAFT status when cancelled during SUBMITTING`() = runTest {
        val dao = db.dramaDao()
        val configStore = SecureConfigStore(context)
        val shotsDir = File(context.cacheDir, "test_shots_cancel").apply { mkdirs() }
        val httpClient = OkHttpClient()
        val support = HttpAdapterSupport(httpClient)
        val registry = VideoModelAdapterRegistry(
            listOf(
                VolcengineSeedanceAdapter(support),
                KlingVideoAdapter(support),
                MiniMaxHailuoAdapter(support),
                DashScopeWanxAdapter(support),
                RunwayVideoAdapter(support),
                CustomRestVideoAdapter(support),
                LocalDemoVideoAdapter(LocalDramaVideoSynthesizer(), shotsDir)
            )
        )
        configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                baseUrl = server.url("/api/v3").toString(),
                modelName = "doubao-seedance-test",
                apiKey = "test_api_key",
                pollIntervalMs = 50L
            )
        )
        val proj = DramaProject(id = "p_cancel", title = "取消测试", genre = DramaGenre.AI_COMIC, logline = "测试", defaultProviderId = "seedance")
        val ep = Episode("e_cancel", "p_cancel", 1, "第1集", "开篇")
        val shot = StoryboardShot(
            id = "sh_cancel",
            episodeId = "e_cancel",
            projectId = "p_cancel",
            shotIndex = 1,
            visualPrompt = "测试取消",
            dialogue = "取消测试台词",
            providerId = "seedance",
            status = ShotStatus.DRAFT
        )
        dao.upsertProject(proj.toEntity())
        dao.upsertEpisode(ep.toEntity())
        dao.upsertShot(shot.toEntity())

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBodyDelay(5, TimeUnit.SECONDS)
                .setBody("""{"id":"task_slow"}""")
        )

        val coordinator = VideoGenerationCoordinator(dao, configStore, registry, httpClient, shotsDir)
        val job = async { coordinator.generateShot("sh_cancel") }
        delay(50)
        job.cancel()
        try {
            job.await()
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // Expected
        }
        job.join()

        val persisted = dao.getShot("sh_cancel")!!
        assertEquals(ShotStatus.DRAFT.name, persisted.statusName)
    }
}
