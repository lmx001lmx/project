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
class DramaRepositoryWave3Test {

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
        testRootDir = File(context.cacheDir, "wave3_repo_ext_${UUID.randomUUID().toString().take(8)}").apply {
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

    private fun buildRepository(subDirName: String = "repo_w3"): DramaRepository {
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
            appContext = context
        )
    }

    private data class SeedFixture(
        val project: DramaProject,
        val ep1: Episode,
        val ep2: Episode,
        val shot1: StoryboardShot,
        val shot2: StoryboardShot,
        val shot3: StoryboardShot
    )

    private suspend fun seedFixture(
        projectId: String = "proj_w3_${UUID.randomUUID().toString().take(6)}"
    ): SeedFixture {
        val dao = db.dramaDao()
        val project = DramaProject(
            id = projectId,
            title = "长安暗夜录",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "暴雨夜长安古巷迷案重重",
            visualStyle = "电影级真人写实，胶片颗粒"
        )
        val char1 = CharacterAsset(
            id = "char_shenyan",
            projectId = projectId,
            name = "沈砚",
            roleTag = "男主",
            appearancePrompt = "剑眉星目，玄衣佩刀",
            wardrobePrompt = "玄色织金暗纹长袍"
        )
        val ep1 = Episode(
            id = "ep_1_$projectId",
            projectId = projectId,
            episodeNumber = 1,
            title = "雨夜青石巷",
            synopsis = "沈砚在暴雨夜追踪线索",
            hookEnding = "黑衣人转身亮出令牌"
        )
        val ep2 = Episode(
            id = "ep_2_$projectId",
            projectId = projectId,
            episodeNumber = 2,
            title = "古刹暗影",
            synopsis = "破庙对峙揭开幕后黑手",
            hookEnding = "钟声骤响"
        )
        val clip1 = File(testRootDir, "clip_1.mp4").apply { writeBytes(ByteArray(32) { 1 }) }
        val clip2 = File(testRootDir, "clip_2.mp4").apply { writeBytes(ByteArray(32) { 2 }) }
        val shot1 = StoryboardShot(
            id = "shot_1_$projectId",
            episodeId = ep1.id,
            projectId = projectId,
            shotIndex = 1,
            scale = ShotScale.WS,
            cameraMovement = CameraMovement.FIXED,
            characterIds = listOf(char1.id),
            visualPrompt = "暴雨倾盆的青石巷，沈砚提灯前行",
            dialogue = "今夜雨太大，线索快被冲走了。",
            narration = "长安城子时，暴雨如注。",
            durationSeconds = 5,
            status = ShotStatus.COMPLETED,
            localVideoPath = clip1.absolutePath
        )
        val shot2 = StoryboardShot(
            id = "shot_2_$projectId",
            episodeId = ep1.id,
            projectId = projectId,
            shotIndex = 2,
            scale = ShotScale.CU,
            cameraMovement = CameraMovement.FIXED,
            characterIds = listOf(char1.id),
            visualPrompt = "沈砚特写，雨水顺着眉骨滑落",
            dialogue = "出来吧，我听见你的脚步声了。",
            durationSeconds = 4,
            status = ShotStatus.COMPLETED,
            localVideoPath = clip2.absolutePath
        )
        val shot3 = StoryboardShot(
            id = "shot_3_$projectId",
            episodeId = ep2.id,
            projectId = projectId,
            shotIndex = 1,
            scale = ShotScale.MS,
            cameraMovement = CameraMovement.PUSH_IN,
            characterIds = listOf(char1.id),
            visualPrompt = "古刹大殿内烛火摇曳",
            dialogue = "原来幕后主使是你。",
            durationSeconds = 6,
            status = ShotStatus.DRAFT
        )

        dao.upsertProject(project.toEntity())
        dao.upsertCharacter(char1.toEntity())
        dao.upsertEpisodes(listOf(ep1.toEntity(), ep2.toEntity()))
        dao.upsertShots(listOf(shot1.toEntity(), shot2.toEntity(), shot3.toEntity()))

        return SeedFixture(project, ep1, ep2, shot1, shot2, shot3)
    }

    @Test
    fun exportEpisodeAndProjectFcpXmlBundles_succeedsWithMarkersAndChapters() = runTest {
        val repo = buildRepository()
        val fixture = seedFixture()

        repo.addShotReviewNote(
            projectId = fixture.project.id,
            episodeId = fixture.ep1.id,
            shotId = fixture.shot1.id,
            tag = ReviewIssueTag.COMPOSITION,
            comment = "压暗背景高光"
        )

        val epXmlFile = File(testRootDir, "out_ep1.fcpxml")
        val epResult = repo.exportEpisodeFcpXmlBundle(
            projectId = fixture.project.id,
            episodeId = fixture.ep1.id,
            outputFile = epXmlFile
        )
        assertTrue(epResult.xmlFile.exists())
        assertEquals(1, epResult.episodeCount)
        assertEquals(2, epResult.shotCount)
        assertTrue(epResult.markerCount >= 1)
        val epXmlText = epResult.xmlFile.readText()
        assertTrue(epXmlText.contains("<fcpxml version=\"1.10\">"))
        assertTrue(epXmlText.contains("压暗背景高光"))

        val projectXmlFile = File(testRootDir, "out_project.fcpxml")
        val projectResult = repo.exportProjectFcpXmlBundle(
            projectId = fixture.project.id,
            outputFile = projectXmlFile
        )
        assertTrue(projectResult.xmlFile.exists())
        assertEquals(2, projectResult.episodeCount)
        assertEquals(3, projectResult.shotCount)
        val projectXmlText = projectResult.xmlFile.readText()
        assertTrue(projectXmlText.contains("<chapter-marker"))
        assertTrue(projectXmlText.contains("雨夜青石巷"))
        assertTrue(projectXmlText.contains("古刹暗影"))
    }

    @Test
    fun exportEpisodeAssSubtitles_includesCharacterNameAndBilingualTranslation() = runTest {
        val repo = buildRepository()
        val fixture = seedFixture()

        val assFile = File(testRootDir, "ep1_bilingual.ass")
        val resultFile = repo.exportEpisodeAssSubtitles(
            projectId = fixture.project.id,
            episodeId = fixture.ep1.id,
            outputFile = assFile,
            translations = mapOf(
                fixture.shot2.id to "Come out, I heard your footsteps."
            )
        )

        assertTrue(resultFile.exists())
        val content = resultFile.readText()
        assertTrue(content.contains("[Script Info]"))
        assertTrue(content.contains("[V4+ Styles]"))
        assertTrue(content.contains("[Events]"))
        assertTrue(content.contains("Style: BilingualSub"))
        assertTrue(content.contains("沈砚"))
        assertTrue(content.contains("Come out, I heard your footsteps."))
    }

    @Test
    fun applyPromptPresetToEpisodeShots_skipsLockedShotsAndSavesAutoSnapshot() = runTest {
        val repo = buildRepository()
        val fixture = seedFixture()

        // 锁定第 1 镜，仅第 2 镜允许被批量预设修改
        val isLocked = repo.toggleShotLocked(fixture.shot1.id)
        assertTrue(isLocked)

        val preset = PromptPreset(
            id = "test_noir_preset",
            name = "黑色悬疑冷光",
            category = PresetCategory.CINEMA_LIGHTING,
            lensSpec = "35mm anamorphic lens",
            lightingSpec = "low-key chiaroscuro rim light",
            colorGradeSpec = "teal and amber film grade",
            cameraMovement = CameraMovement.PUSH_IN,
            promptSuffix = "cinematic 4k film grain"
        )

        val modifiedCount = repo.applyPromptPresetToEpisodeShots(
            projectId = fixture.project.id,
            episodeId = fixture.ep1.id,
            preset = preset
        )
        assertEquals(1, modifiedCount)

        val shotsAfter = repo.observeEpisodeShots(fixture.ep1.id).first().sortedBy { it.shotIndex }
        val updatedShot1 = shotsAfter.first { it.id == fixture.shot1.id }
        val updatedShot2 = shotsAfter.first { it.id == fixture.shot2.id }

        // 已锁定镜头原样保留
        assertEquals(fixture.shot1.visualPrompt, updatedShot1.visualPrompt)
        assertEquals(CameraMovement.FIXED, updatedShot1.cameraMovement)

        // 未锁定镜头已应用预设并更新运镜
        assertTrue(updatedShot2.visualPrompt.contains("35mm anamorphic lens"))
        assertTrue(updatedShot2.visualPrompt.contains("cinematic 4k film grain"))
        assertEquals(CameraMovement.PUSH_IN, updatedShot2.cameraMovement)

        // 自动触发了应用前快照
        val snapshots = repo.listEpisodeSnapshots(fixture.ep1.id)
        assertTrue(snapshots.isNotEmpty())
        assertTrue(snapshots.any { it.label.contains("黑色悬疑冷光") })

        // 幂等校验：再次应用相同预设不再重复修改
        val secondRunModified = repo.applyPromptPresetToEpisodeShots(
            projectId = fixture.project.id,
            episodeId = fixture.ep1.id,
            preset = preset
        )
        assertEquals(0, secondRunModified)
    }

    @Test
    fun buildProjectPublishPackage_generatesMetadataCopyAssetsAndZip() = runTest {
        val repo = buildRepository()
        val fixture = seedFixture()

        val dummyVideo = File(testRootDir, "master.mp4").apply { writeBytes(ByteArray(128) { 7 }) }
        val dummyCover = File(testRootDir, "cover.jpg").apply { writeBytes(ByteArray(64) { 9 }) }
        val outputRoot = File(testRootDir, "publish_out").apply { mkdirs() }

        val result = repo.buildProjectPublishPackage(
            projectId = fixture.project.id,
            platform = PublishPlatformPreset.BILIBILI_1080P,
            videoFile = dummyVideo,
            coverFile = dummyCover,
            outputRootDir = outputRoot
        )

        assertEquals(PublishPlatformPreset.BILIBILI_1080P, result.platform)
        assertTrue(result.packageDir.isDirectory)
        assertTrue(result.metadataJsonFile.exists())
        assertTrue(result.publishCopyFile.exists())
        assertNotNull(result.zipFile)
        assertTrue(result.zipFile!!.exists())
        assertEquals(2, result.copiedAssetCount)

        val copyText = result.publishCopyFile.readText()
        assertTrue(copyText.contains("长安暗夜录"))
        assertTrue(copyText.contains("雨夜青石巷"))
    }

    @Test
    fun continuityStoreAndPresetStoreFactories_persistInSpecifiedBaseDir() {
        val repo = buildRepository()
        val continuityDir = File(testRootDir, "continuity_store").apply { mkdirs() }
        val presetDir = File(testRootDir, "preset_store").apply { mkdirs() }

        val cStore = repo.continuityStore(continuityDir)
        cStore.upsertEntry(
            ContinuityEntry(
                id = "entry_1",
                projectId = "proj_demo",
                category = ContinuityCategory.INJURY_MAKEUP,
                subjectName = "沈砚",
                description = "左臂缠有渗血白纱布",
                startEpisodeIndex = 1,
                endEpisodeIndex = 3
            )
        )
        val active = cStore.resolveActiveForEpisode("proj_demo", episodeIndex = 2)
        assertEquals(1, active.size)
        assertEquals("左臂缠有渗血白纱布", active.first().description)

        val pStore = repo.presetStore(presetDir)
        assertTrue(pStore.listAllPresets().isNotEmpty())
        val saved = pStore.saveCustomPreset(
            PromptPreset(
                id = "custom_test_1",
                name = "测试胶片预设",
                category = PresetCategory.CUSTOM,
                lensSpec = "50mm prime",
                lightingSpec = "soft moonlight",
                colorGradeSpec = "muted cyan",
                promptSuffix = "photorealistic"
            )
        )
        assertEquals("custom_test_1", pStore.getPresetById(saved.id)?.id)
    }
}
