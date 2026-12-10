package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.CloudTtsService
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.PreflightStatus
import com.huangguo.drama.data.remote.ProductionPreflightChecker
import com.huangguo.drama.data.remote.ProviderCircuitBreaker
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Wave5ContinuityAndSafetyPipelineTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        ProviderCircuitBreaker.shared.resetAll()
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = File(context.cacheDir, "wave5_cont_safety_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        ProviderCircuitBreaker.shared.resetAll()
        db.close()
        testRootDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun buildRepository(subDirName: String = "repo_cont"): DramaRepository {
        val deviceRoot = File(testRootDir, subDirName).apply { mkdirs() }
        val exportsDir = File(deviceRoot, "exports").apply { mkdirs() }
        val keyframesDir = File(deviceRoot, "keyframes").apply { mkdirs() }
        val audioDir = File(deviceRoot, "audio").apply { mkdirs() }
        val shotsDir = File(deviceRoot, "shots").apply { mkdirs() }
        val theaterCacheDir = File(deviceRoot, "theater_cache").apply { mkdirs() }
        val okHttpClient = OkHttpClient()
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val configStore = SecureConfigStore(context)
        val synthesizer = LocalDramaVideoSynthesizer()

        val fakeAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.LOCAL_DEMO
            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission = VideoTaskSubmission(
                taskId = "task_${request.shotId}",
                immediateVideoUrl = File(shotsDir, "fake_${request.shotId}.mp4").absolutePath
            )

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.SUCCEEDED,
                progressPercent = 100,
                videoUrl = submission.immediateVideoUrl
            )

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "OK", 10L)
        }

        val registry = VideoModelAdapterRegistry(listOf(fakeAdapter))
        val coordinator = VideoGenerationCoordinator(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            httpClient = okHttpClient,
            shotsDir = shotsDir
        )
        return DramaRepository(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            coordinator = coordinator,
            scriptGenerator = LlmScriptGenerator(httpSupport),
            synthesizer = synthesizer,
            episodeAssembler = EpisodeVideoAssembler(context),
            theaterCacheDir = theaterCacheDir,
            exportsDir = exportsDir,
            imageService = ImageGenerationService(httpSupport, keyframesDir),
            cloudTtsService = CloudTtsService(okHttpClient, audioDir, context),
            keyframesDir = keyframesDir,
            audioDir = audioDir,
            httpSupport = httpSupport,
            appContext = context
        )
    }

    @Test
    fun previewCompiledShotPrompt_injectsActiveContinuityOnlyWhenApplicable() = runTest {
        val repo = buildRepository("repo_continuity_inject")
        val dao = db.dramaDao()
        val projectId = "proj_cont_${UUID.randomUUID().toString().take(6)}"
        val ep2Id = "${projectId}_ep2"
        val charId = "${projectId}_char_lin"
        val shotId = "${ep2Id}_shot1"

        val project = DramaProject(
            id = projectId,
            title = "雪夜长安",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "风雪夜查案",
            visualStyle = "电影级冷调古装写实"
        )
        val ep2 = Episode(
            id = ep2Id,
            projectId = projectId,
            episodeNumber = 2,
            title = "第二集·暗巷追踪",
            synopsis = "主角带伤追查线索"
        )
        val character = CharacterAsset(
            id = charId,
            projectId = projectId,
            name = "林清霜",
            roleTag = "主角",
            appearancePrompt = "黑衣劲装，神色冷峻",
            wardrobePrompt = "玄色披风",
            outfitState = "玄色披风"
        )
        val shot = StoryboardShot(
            id = shotId,
            episodeId = ep2Id,
            projectId = projectId,
            shotIndex = 1,
            scale = ShotScale.MS,
            cameraMovement = CameraMovement.PUSH_IN,
            durationSeconds = 5,
            characterIds = listOf(charId),
            visualPrompt = "林清霜在雨夜青石巷中停下脚步，回头警觉观察",
            dialogue = "林清霜：有人在暗中盯着我们。",
            status = ShotStatus.DRAFT
        )

        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(ep2.toEntity())
        dao.upsertCharacters(listOf(character.toEntity()))
        dao.upsertShots(listOf(shot.toEntity()))

        // 1. 无连续性条目时，不注入连续性约束
        val baseline = repo.previewCompiledShotPrompt(projectId, shotId).getOrThrow()
        assertFalse(
            "无连续性条目时不应包含连续性约束前缀",
            baseline.positivePrompt.contains("跨集服化道与状态连续性约束")
        )

        // 2. 写入一条第 2 集生效的伤势状态 + 一条仅第 5 集生效的道具状态
        val store = repo.continuityStore(context.filesDir)
        try {
            store.upsertEntry(
                ContinuityEntry(
                    id = "cont_active_ep2",
                    projectId = projectId,
                    category = ContinuityCategory.INJURY_MAKEUP,
                    subjectName = "林清霜",
                    description = "左眉骨有细长纱布包扎",
                    startEpisodeIndex = 1,
                    endEpisodeIndex = 3,
                    isActive = true
                )
            )
            store.upsertEntry(
                ContinuityEntry(
                    id = "cont_future_ep5",
                    projectId = projectId,
                    category = ContinuityCategory.PROP,
                    subjectName = "林清霜",
                    description = "手持金色虎符",
                    startEpisodeIndex = 5,
                    endEpisodeIndex = 6,
                    isActive = true
                )
            )

            val compiledWithContinuity = repo.previewCompiledShotPrompt(projectId, shotId).getOrThrow()
            assertTrue(
                "应自动注入跨集连续性约束前缀",
                compiledWithContinuity.positivePrompt.contains("跨集服化道与状态连续性约束")
            )
            assertTrue(
                "应包含第2集生效的伤势连续性描述",
                compiledWithContinuity.positivePrompt.contains("左眉骨有细长纱布包扎")
            )
            assertFalse(
                "不应注入尚未生效的第5集状态",
                compiledWithContinuity.positivePrompt.contains("手持金色虎符")
            )
        } finally {
            store.deleteEntry(projectId, "cont_active_ep2")
            store.deleteEntry(projectId, "cont_future_ep5")
        }
    }

    @Test
    fun checkPromptSafetyReadiness_reportsReadyWarnAndErrorAccurately() {
        val checker = ProductionPreflightChecker()

        assertTrue(checker.checkPromptSafetyReadiness(emptyList()).isEmpty())

        val safeShot = StoryboardShot(
            id = "s_safe",
            episodeId = "ep1",
            projectId = "p1",
            shotIndex = 1,
            visualPrompt = "晨雾笼罩的江南古镇石桥，摄影机缓慢推进，自然电影光影",
            dialogue = ""
        )
        val safeItems = checker.checkPromptSafetyReadiness(listOf(safeShot))
        assertEquals(1, safeItems.size)
        assertEquals(ProductionPreflightChecker.STAGE_PROMPT_SAFETY, safeItems.first().stage)
        assertEquals(PreflightStatus.READY, safeItems.first().status)

        val overflowShot = safeShot.copy(
            id = "s_long",
            shotIndex = 2,
            visualPrompt = "冷峻的雨夜长街镜头缓慢横移，湿润地面反射霓虹灯光。".repeat(45)
        )
        val warnItems = checker.checkPromptSafetyReadiness(listOf(safeShot, overflowShot))
        assertEquals(1, warnItems.size)
        assertEquals(PreflightStatus.WARN, warnItems.first().status)
        assertTrue(warnItems.first().detail.contains("镜#2"))

        val highRiskShot = safeShot.copy(
            id = "s_high",
            shotIndex = 3,
            visualPrompt = "战场上鲜血四溅，敌人被开膛破肚"
        )
        val errorItems = checker.checkPromptSafetyReadiness(listOf(safeShot, highRiskShot))
        assertEquals(1, errorItems.size)
        assertEquals(PreflightStatus.ERROR, errorItems.first().status)
        assertTrue(errorItems.first().detail.contains("镜#3"))
        assertTrue(errorItems.first().actionHint.contains("过审自检"))
    }
}
