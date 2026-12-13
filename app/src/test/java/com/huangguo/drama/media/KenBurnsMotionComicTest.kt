package com.huangguo.drama.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
class KenBurnsMotionComicTest {

    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private val synthesizer = LocalDramaVideoSynthesizer()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `computeKenBurnsTransform handles PUSH_IN and PULL_OUT scaling smoothly`() {
        val pushStart = synthesizer.computeKenBurnsTransform(0f, "PUSH_IN", 544, 960, 544, 960)
        val pushMid = synthesizer.computeKenBurnsTransform(0.5f, "PUSH_IN", 544, 960, 544, 960)
        val pushEnd = synthesizer.computeKenBurnsTransform(1f, "PUSH_IN", 544, 960, 544, 960)

        assertEquals(1.0f, pushStart.scale, 1e-4f)
        assertEquals(1.08f, pushMid.scale, 1e-4f)
        assertEquals(1.16f, pushEnd.scale, 1e-4f)
        assertTrue(pushEnd.scale > pushMid.scale && pushMid.scale > pushStart.scale)

        val pullStart = synthesizer.computeKenBurnsTransform(0f, "PULL_OUT", 544, 960, 544, 960)
        val pullMid = synthesizer.computeKenBurnsTransform(0.5f, "PULL_OUT", 544, 960, 544, 960)
        val pullEnd = synthesizer.computeKenBurnsTransform(1f, "PULL_OUT", 544, 960, 544, 960)

        assertEquals(1.16f, pullStart.scale, 1e-4f)
        assertEquals(1.08f, pullMid.scale, 1e-4f)
        assertEquals(1.0f, pullEnd.scale, 1e-4f)
        assertTrue(pullStart.scale > pullMid.scale && pullMid.scale > pullEnd.scale)
    }

    @Test
    fun `computeKenBurnsTransform handles PAN_UP ORBIT FOLLOW and FIXED`() {
        val panStart = synthesizer.computeKenBurnsTransform(0f, "PAN_UP", 544, 960, 544, 960)
        val panMid = synthesizer.computeKenBurnsTransform(0.5f, "PAN_UP", 544, 960, 544, 960)
        val panEnd = synthesizer.computeKenBurnsTransform(1f, "PAN_UP", 544, 960, 544, 960)

        assertEquals(1.12f, panStart.scale, 1e-4f)
        assertEquals(1.12f, panMid.scale, 1e-4f)
        assertEquals(1.12f, panEnd.scale, 1e-4f)
        assertTrue(panEnd.translateY > panMid.translateY && panMid.translateY > panStart.translateY)
        assertEquals(0f, panEnd.translateY, 1e-3f)

        val orbitQ1 = synthesizer.computeKenBurnsTransform(0.25f, "ORBIT", 544, 960, 544, 960)
        val orbitQ3 = synthesizer.computeKenBurnsTransform(0.75f, "ORBIT", 544, 960, 544, 960)
        assertTrue(orbitQ1.translateX > 0f || orbitQ1.translateX > orbitQ3.translateX)
        assertTrue(orbitQ1.translateX != orbitQ3.translateX)

        val followQ1 = synthesizer.computeKenBurnsTransform(0.25f, "FOLLOW", 544, 960, 544, 960)
        val followQ3 = synthesizer.computeKenBurnsTransform(0.75f, "FOLLOW", 544, 960, 544, 960)
        assertTrue(followQ1.translateX != followQ3.translateX)
        assertTrue(followQ1.scale >= 1.08f)

        // Wide source image into vertical destination should centerCrop stably in FIXED
        val fixedStart = synthesizer.computeKenBurnsTransform(0f, "FIXED", 1920, 1080, 544, 960)
        val fixedEnd = synthesizer.computeKenBurnsTransform(1f, "FIXED", 1920, 1080, 544, 960)
        assertEquals(fixedStart, fixedEnd)
        val expectedScale = 960f / 1080f
        assertEquals(expectedScale, fixedStart.scale, 1e-4f)
        assertEquals((544f - 1920f * expectedScale) / 2f, fixedStart.translateX, 1e-2f)
        assertEquals(0f, fixedStart.translateY, 1e-2f)
    }

    @Test
    fun `decodeSampledKeyframe decodes valid PNG with sampling and returns null on invalid paths`() {
        val pngFile = File(context.cacheDir, "test_ken_burns_kf.png")
        val rawBmp = Bitmap.createBitmap(1088, 1920, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.CYAN)
        }
        FileOutputStream(pngFile).use { out ->
            rawBmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        rawBmp.recycle()

        val decoded = synthesizer.decodeSampledKeyframe(pngFile.absolutePath, 544, 960)
        assertNotNull(decoded)
        assertEquals(544, decoded!!.width)
        assertEquals(960, decoded.height)
        decoded.recycle()
        pngFile.delete()

        assertNull(synthesizer.decodeSampledKeyframe("", 544, 960))
        assertNull(synthesizer.decodeSampledKeyframe(File(context.cacheDir, "missing_kf.png").absolutePath, 544, 960))
    }

    @Test
    fun `VideoGenerationCoordinator forwards keyframeLocalPath and cameraMovement to adapter`() = runTest {
        val dao = db.dramaDao()
        val configStore = SecureConfigStore(context)
        val shotsDir = File(context.cacheDir, "kb_coord_shots").apply { mkdirs() }
        var capturedRequest: VideoGenerationRequest? = null

        val fakeLocalAdapter = object : VideoModelAdapter {
            override val providerType = VideoProviderType.LOCAL_DEMO
            override suspend fun submitTask(config: VideoModelConfig, request: VideoGenerationRequest): VideoTaskSubmission {
                capturedRequest = request
                val out = File(shotsDir, "fake_${request.shotId}.mp4").apply {
                    writeBytes(com.huangguo.drama.testutil.mp4HeaderFixture())
                }
                return VideoTaskSubmission(
                    taskId = "local_${request.shotId}",
                    immediateVideoUrl = out.absolutePath
                )
            }

            override suspend fun pollStatus(config: VideoModelConfig, submission: VideoTaskSubmission) =
                VideoTaskStatusResult(submission.taskId, RemoteTaskPhase.SUCCEEDED, 100, submission.immediateVideoUrl)

            override suspend fun testConnection(config: VideoModelConfig) =
                ConnectionTestResult(true, 200, "ok", 1)
        }

        val registry = VideoModelAdapterRegistry(listOf(fakeLocalAdapter))
        val coordinator = VideoGenerationCoordinator(dao, configStore, registry, OkHttpClient(), shotsDir)

        val project = DramaProject(
            id = "proj_kb",
            title = "漫剧测试",
            genre = DramaGenre.AI_COMIC,
            logline = "测试分镜",
            defaultProviderId = "local_demo"
        )
        val episode = Episode("ep_kb", "proj_kb", 1, "第1集", "梗概")
        val shot = StoryboardShot(
            id = "shot_kb_1",
            episodeId = "ep_kb",
            projectId = "proj_kb",
            shotIndex = 1,
            scale = ShotScale.CU,
            cameraMovement = CameraMovement.PAN_UP,
            visualPrompt = "霓虹雨夜主角抬头",
            dialogue = "「终于开始了。」",
            providerId = "local_demo",
            keyframeLocalPath = "/tmp/fake_keyframe_01.png"
        )
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShot(shot.toEntity())

        val result = coordinator.generateShot("shot_kb_1")
        assertTrue(result.isSuccess)
        assertNotNull(capturedRequest)
        assertEquals("/tmp/fake_keyframe_01.png", capturedRequest!!.keyframeLocalPath)
        assertEquals(CameraMovement.PAN_UP.name, capturedRequest!!.cameraMovement)
    }
}
