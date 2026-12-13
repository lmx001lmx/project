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
import com.huangguo.drama.data.remote.ProviderCircuitBreaker
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CameraMovement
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
import com.huangguo.drama.media.PublishPlatformPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DramaRepositoryWave5Test {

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
        testRootDir = File(context.cacheDir, "wave5_repo_ext_${UUID.randomUUID().toString().take(8)}").apply {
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

    private fun buildRepository(subDirName: String = "repo_w5"): DramaRepository {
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
            ): VideoTaskSubmission {
                val outFile = File(shotsDir, "fake_${request.shotId}.mp4").apply {
                    writeBytes(ByteArray(64) { idx -> (idx + 1).toByte() })
                }
                return VideoTaskSubmission(
                    taskId = "task_${request.shotId}",
                    immediateVideoUrl = outFile.absolutePath
                )
            }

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
            appContext = context,
            roomDatabase = db
        )
    }

    private suspend fun seedProjectAndEpisode(
        projectId: String = "proj_w5_${UUID.randomUUID().toString().take(6)}",
        shotsBuilder: (String, String) -> List<StoryboardShot>
    ): Triple<DramaProject, Episode, List<StoryboardShot>> {
        val dao = db.dramaDao()
        val project = DramaProject(
            id = projectId,
            title = "孤城暗影",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "风雪孤城中的暗线博弈",
            visualStyle = "冷月古装电影感，35mm自然光影"
        )
        val episode = Episode(
            id = "ep_1_$projectId",
            projectId = projectId,
            episodeNumber = 1,
            title = "夜入孤城",
            synopsis = "主角潜入孤城探查真相",
            hookEnding = "密道石门轰然开启"
        )
        val shots = shotsBuilder(projectId, episode.id)
        dao.upsertProject(project.toEntity())
        dao.upsertEpisodes(listOf(episode.toEntity()))
        dao.upsertShots(shots.map { it.toEntity() })
        return Triple(project, episode, shots)
    }

    @Test
    fun lintAndAutoSanitizeEpisodePrompts_rewritesUnlockedRiskyShotsSkipsLockedAndSavesSnapshot() = runTest {
        val repo = buildRepository("repo_w5_lint")
        val (project, episode, shots) = seedProjectAndEpisode { projId, epId ->
            listOf(
                StoryboardShot(
                    id = "shot_1_$projId",
                    episodeId = epId,
                    projectId = projId,
                    shotIndex = 1,
                    scale = ShotScale.MS,
                    cameraMovement = CameraMovement.PUSH_IN,
                    visualPrompt = "古战场刀光闪烁，鲜血四溅，侠客挥剑迎敌",
                    dialogue = "",
                    durationSeconds = 5,
                    status = ShotStatus.DRAFT
                ),
                StoryboardShot(
                    id = "shot_2_$projId",
                    episodeId = epId,
                    projectId = projId,
                    shotIndex = 2,
                    scale = ShotScale.WS,
                    cameraMovement = CameraMovement.FIXED,
                    visualPrompt = "荒野黄昏尸横遍野，残旗在风中摇曳",
                    dialogue = "",
                    durationSeconds = 5,
                    status = ShotStatus.DRAFT
                ),
                StoryboardShot(
                    id = "shot_3_$projId",
                    episodeId = epId,
                    projectId = projId,
                    shotIndex = 3,
                    scale = ShotScale.CU,
                    cameraMovement = CameraMovement.ORBIT,
                    visualPrompt = "青石巷口灯笼微晃，雨丝落在屋檐",
                    dialogue = "",
                    durationSeconds = 4,
                    status = ShotStatus.DRAFT
                )
            )
        }

        val oldVideo = File(testRootDir, "before_edit.mp4").apply { writeText("video") }
        val dao = db.dramaDao()
        dao.upsertShot(shots.first().copy(localVideoPath = oldVideo.path, status = ShotStatus.COMPLETED).toEntity())
        dao.upsertEpisode(episode.copy(exportedVideoPath = oldVideo.path, exportedAt = System.currentTimeMillis()).toEntity())
        val initialLint = repo.lintEpisodePrompts(episode.id)
        assertEquals(3, initialLint.totalShots)
        assertEquals(2, initialLint.riskyShotCount)
        assertTrue(initialLint.highRiskCount >= 2)

        // 锁定第 2 个高危镜头，验证改写时严格跳过
        val lockedShot = shots[1]
        assertTrue(repo.toggleShotLocked(lockedShot.id))

        val modifiedCount = repo.autoSanitizeEpisodePrompts(
            projectId = project.id,
            episodeId = episode.id
        )
        assertEquals(1, modifiedCount)

        val persistedById = repo.observeEpisodeShots(episode.id).first().associateBy { it.id }
        val updatedShot1 = persistedById[shots[0].id]!!
        val persistedLockedShot2 = persistedById[lockedShot.id]!!
        val unchangedShot3 = persistedById[shots[2].id]!!

        assertFalse(updatedShot1.visualPrompt.contains("鲜血四溅"))
        assertEquals(ShotStatus.DRAFT, updatedShot1.status)
        assertEquals("", updatedShot1.localVideoPath)
        assertEquals("", dao.getEpisode(episode.id)?.exportedVideoPath)
        assertEquals(lockedShot.visualPrompt, persistedLockedShot2.visualPrompt)
        assertEquals(shots[2].visualPrompt, unchangedShot3.visualPrompt)

        val snapshots = repo.listEpisodeSnapshots(episode.id)
        assertTrue(snapshots.isNotEmpty())
        assertTrue(snapshots.first().label.contains("提示词安全改写"))
        assertEquals(oldVideo.path, snapshots.first().shots.first().localVideoPath)
        assertTrue(oldVideo.isFile)
    }

    @Test
    fun analyzeAndAutoOptimizeEpisodePacing_breaksMonotonySkipsLockedShotsAndSavesSnapshot() = runTest {
        val repo = buildRepository("repo_w5_pacing")
        val (project, episode, shots) = seedProjectAndEpisode { projId, epId ->
            (1..5).map { idx ->
                StoryboardShot(
                    id = "shot_${idx}_$projId",
                    episodeId = epId,
                    projectId = projId,
                    shotIndex = idx,
                    scale = ShotScale.MS,
                    cameraMovement = CameraMovement.FIXED,
                    visualPrompt = "第 $idx 镜，长街对峙，风雪渐急",
                    dialogue = "",
                    durationSeconds = 5,
                    status = ShotStatus.DRAFT
                )
            }
        }

        val beforeReport = repo.analyzeEpisodePacing(episode.id)
        assertEquals(5, beforeReport.totalShots)
        assertEquals(5, beforeReport.maxConsecutiveSameScale)
        assertEquals(5, beforeReport.maxConsecutiveSameMovement)
        assertTrue(beforeReport.issues.isNotEmpty())

        // 锁定第 2 镜，确保节奏一键优化跳过锁定镜头
        val lockedShot = shots[1]
        assertTrue(repo.toggleShotLocked(lockedShot.id))

        val optimizeResult = repo.autoOptimizeEpisodePacing(
            projectId = project.id,
            episodeId = episode.id
        )
        assertTrue(optimizeResult.modifiedCount > 0)
        assertTrue(optimizeResult.afterScore > optimizeResult.beforeScore)

        val persistedById = repo.observeEpisodeShots(episode.id).first().associateBy { it.id }
        val persistedLocked = persistedById[lockedShot.id]!!
        assertEquals(ShotScale.MS, persistedLocked.scale)
        assertEquals(CameraMovement.FIXED, persistedLocked.cameraMovement)
        assertEquals(5, persistedLocked.durationSeconds)

        val afterReport = repo.analyzeEpisodePacing(episode.id)
        assertTrue(afterReport.rhythmScore > beforeReport.rhythmScore)

        val snapshots = repo.listEpisodeSnapshots(episode.id)
        assertTrue(snapshots.isNotEmpty())
        assertTrue(snapshots.first().label.contains("节奏优化"))
    }

    @Test
    fun createProjectFromStyleTemplate_andExportCurrentProjectAsTemplate_roundTripsStyleMoodboardSeedAndPresets() = runTest {
        val repo = buildRepository("repo_w5_template")
        val baseDir = File(testRootDir, "preset_store").apply { mkdirs() }
        val templatesDir = File(testRootDir, "exported_templates").apply { mkdirs() }

        val customPreset = PromptPreset(
            id = "preset_w5_rain_noir",
            name = "雨夜霓虹轮廓光",
            category = PresetCategory.CINEMA_LIGHTING,
            lensSpec = "35mm anamorphic",
            lightingSpec = "cyan and magenta rim light",
            colorGradeSpec = "high contrast noir",
            promptSuffix = "wet asphalt reflections"
        )
        val template = ProjectStyleTemplate(
            templateId = "tpl_w5_cyber_test",
            name = "赛博雨夜测试模板",
            description = "高对比雨夜悬疑短剧专用视觉模板",
            visualStyleTag = "赛博雨夜高对比，霓虹双色轮廓光，35mm胶片质感",
            moodboardPrompt = "Rain-soaked neon alley at midnight, cyan and magenta rim light",
            globalSeed = 20261211L,
            customPresetsJson = PromptPresetStore.encodePresetsJson(listOf(customPreset)),
            defaultPlatformName = PublishPlatformPreset.DOUYIN_VERTICAL.name
        )

        val createdProject = repo.createProjectFromStyleTemplate(
            title = "暗夜霓虹档案",
            template = template,
            baseDir = baseDir,
            providerId = "kling"
        )

        assertEquals("暗夜霓虹档案", createdProject.title)
        assertEquals(template.visualStyleTag, createdProject.visualStyle)
        assertEquals("kling", createdProject.defaultProviderId)
        assertEquals(PublishPlatformPreset.DOUYIN_VERTICAL.aspectRatio, createdProject.aspectRatio)
        assertTrue(createdProject.storyBibleNotes.contains(template.moodboardPrompt))

        val persistedProject = repo.observeProject(createdProject.id).first()
        assertNotNull(persistedProject)
        assertEquals(template.visualStyleTag, persistedProject!!.visualStyle)

        val styleControls = repo.getProjectStyleControls(createdProject.id)
        assertEquals(20261211L, styleControls.globalSeed)

        val importedPresets = repo.presetStore(baseDir).listCustomPresets()
        assertEquals(1, importedPresets.size)
        assertEquals("preset_w5_rain_noir", importedPresets.first().id)

        val exportedFile = repo.exportCurrentProjectAsTemplate(
            projectId = createdProject.id,
            templateName = "我的赛博复刻模板",
            templatesDir = templatesDir,
            baseDir = baseDir
        )

        assertTrue(exportedFile.exists())
        assertTrue(exportedFile.name.endsWith(".json"))

        val reloaded = ProjectTemplateManager.loadTemplateFromFile(exportedFile)
        assertEquals("我的赛博复刻模板", reloaded.name)
        assertEquals(template.visualStyleTag, reloaded.visualStyleTag)
        assertEquals(template.moodboardPrompt, reloaded.moodboardPrompt)
        assertEquals(20261211L, reloaded.globalSeed)
        assertEquals(PublishPlatformPreset.DOUYIN_VERTICAL.name, reloaded.defaultPlatformName)
        assertTrue(reloaded.customPresetsJson.contains("preset_w5_rain_noir"))

        val savedTemplates = ProjectTemplateManager.listSavedTemplates(templatesDir)
        assertEquals(1, savedTemplates.size)
        assertEquals(reloaded.templateId, savedTemplates.first().templateId)
    }
}
