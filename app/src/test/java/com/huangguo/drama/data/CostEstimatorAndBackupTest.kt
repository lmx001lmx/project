package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.ImageHostUploader
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.ProductionCostEstimator
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CostEstimatorAndBackupTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = File(context.cacheDir, "cost_backup_test_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        db.close()
        testRootDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun buildRepository(
        configStore: SecureConfigStore = SecureConfigStore(context),
        localAdapter: VideoModelAdapter? = null
    ): DramaRepository {
        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val theaterCacheDir = File(testRootDir, "theater_cache").apply { mkdirs() }
        val exportsDir = File(testRootDir, "exports").apply { mkdirs() }
        val keyframesDir = File(testRootDir, "keyframes").apply { mkdirs() }
        val okHttpClient = OkHttpClient()
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val synthesizer = LocalDramaVideoSynthesizer()
        val effectiveAdapter = localAdapter ?: FakeInstantLocalAdapter(shotsDir)
        val registry = VideoModelAdapterRegistry(listOf(effectiveAdapter))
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
            imageHostUploader = ImageHostUploader(okHttpClient),
            keyframesDir = keyframesDir
        )
    }

    @Test
    fun `ProductionCostEstimator returns zero cost for local demo and counts pending work`() {
        val shots = listOf(
            StoryboardShot(
                id = "s1",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 1,
                scale = ShotScale.CU,
                visualPrompt = "暴雨夜特写",
                dialogue = "今晚谁也别想走。",
                durationSeconds = 5,
                status = ShotStatus.DRAFT
            ),
            StoryboardShot(
                id = "s2",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 2,
                scale = ShotScale.WS,
                visualPrompt = "大厦全景",
                dialogue = "一切才刚刚开始。",
                durationSeconds = 6,
                status = ShotStatus.COMPLETED,
                localVideoPath = File(testRootDir, "already_done.mp4").apply { writeText("video") }.absolutePath,
                localAudioPath = File(testRootDir, "already_audio.wav").apply { writeText("audio") }.absolutePath
            )
        )

        val estimate = ProductionCostEstimator.estimateEpisode(
            shots = shots,
            videoProvider = VideoProviderType.LOCAL_DEMO,
            imageProvider = ImageProviderType.LOCAL_KEYFRAME,
            ttsProvider = TtsProviderType.LOCAL_SYNTH_TTS,
            lipSyncProvider = LipSyncProviderType.DISABLED
        )

        assertEquals(1, estimate.episodeCount)
        assertEquals(2, estimate.shotCount)
        assertEquals(1, estimate.pendingVideoShots)
        assertEquals(5, estimate.totalVideoSeconds)
        assertEquals(1, estimate.estimatedImageCalls)
        assertEquals("今晚谁也别想走。".length, estimate.estimatedTtsChars)
        assertEquals(0, estimate.estimatedLipSyncShots)
        assertEquals(0.0, estimate.estimatedCostCny, 0.0001)
        assertTrue(estimate.estimatedDurationSeconds > 0)
        assertEquals(VideoProviderType.LOCAL_DEMO.shortBadge, estimate.providerLabel)
        assertTrue(estimate.breakdown.isNotEmpty())
    }

    @Test
    fun `ProductionCostEstimator estimates commercial Seedance and Kling with TTS and LatentSync`() {
        val shots = listOf(
            StoryboardShot(
                id = "s1",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 1,
                scale = ShotScale.CU,
                visualPrompt = "主角特写",
                dialogue = "你以为我真的输了吗？",
                durationSeconds = 5,
                status = ShotStatus.DRAFT
            ),
            StoryboardShot(
                id = "s2",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 2,
                scale = ShotScale.ECU,
                visualPrompt = "眼神大特写",
                dialogue = "真正的反击现在开始！",
                durationSeconds = 5,
                status = ShotStatus.FAILED,
                firstFrameUrl = "https://example.com/kf2.jpg"
            ),
            StoryboardShot(
                id = "s3",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 3,
                scale = ShotScale.WS,
                visualPrompt = "雨夜街道全景",
                dialogue = "远处警笛声响起。",
                durationSeconds = 5,
                status = ShotStatus.DRAFT
            )
        )

        val seedanceWithLipSync = ProductionCostEstimator.estimateEpisode(
            shots = shots,
            videoProvider = VideoProviderType.SEEDANCE,
            imageProvider = ImageProviderType.OPENAI_COMPAT,
            ttsProvider = TtsProviderType.FISH_SPEECH,
            lipSyncProvider = LipSyncProviderType.FAL_LATENTSYNC,
            includeLipSync = true
        )
        val seedanceNoLipSync = ProductionCostEstimator.estimateEpisode(
            shots = shots,
            videoProvider = VideoProviderType.SEEDANCE,
            imageProvider = ImageProviderType.OPENAI_COMPAT,
            ttsProvider = TtsProviderType.FISH_SPEECH,
            lipSyncProvider = LipSyncProviderType.FAL_LATENTSYNC,
            includeLipSync = false
        )
        val klingWithLipSync = ProductionCostEstimator.estimateEpisode(
            shots = shots,
            videoProvider = VideoProviderType.KLING,
            imageProvider = ImageProviderType.DASHSCOPE_WANX_IMG,
            ttsProvider = TtsProviderType.MINIMAX_TTS,
            lipSyncProvider = LipSyncProviderType.KLING_LIPSYNC,
            includeLipSync = true
        )

        assertEquals(3, seedanceWithLipSync.pendingVideoShots)
        assertEquals(15, seedanceWithLipSync.totalVideoSeconds)
        // s2 already has firstFrameUrl, so only 2 image calls needed
        assertEquals(2, seedanceWithLipSync.estimatedImageCalls)
        // Only CU and ECU (not WS) are eligible for lip-sync
        assertEquals(2, seedanceWithLipSync.estimatedLipSyncShots)
        assertEquals(0, seedanceNoLipSync.estimatedLipSyncShots)
        assertTrue(seedanceWithLipSync.estimatedCostCny > seedanceNoLipSync.estimatedCostCny)
        assertTrue(klingWithLipSync.estimatedCostCny > seedanceWithLipSync.estimatedCostCny)
        assertEquals(VideoProviderType.SEEDANCE.shortBadge, seedanceWithLipSync.providerLabel)
        assertEquals(VideoProviderType.KLING.shortBadge, klingWithLipSync.providerLabel)
        assertTrue(seedanceWithLipSync.breakdown.any { it.contains("对口型") })
    }

    @Test
    fun `ProductionCostEstimator handles empty shot list and multi-episode project aggregation`() {
        val emptyEpisode = ProductionCostEstimator.estimateEpisode(
            shots = emptyList(),
            videoProvider = VideoProviderType.SEEDANCE,
            imageProvider = ImageProviderType.OPENAI_COMPAT,
            ttsProvider = TtsProviderType.MINIMAX_TTS,
            lipSyncProvider = LipSyncProviderType.FAL_LATENTSYNC
        )
        assertEquals(0, emptyEpisode.shotCount)
        assertEquals(0, emptyEpisode.pendingVideoShots)
        assertEquals(0, emptyEpisode.totalVideoSeconds)
        assertEquals(0, emptyEpisode.estimatedDurationSeconds)
        assertEquals(0.0, emptyEpisode.estimatedCostCny, 0.0001)
        assertTrue(emptyEpisode.breakdown.isNotEmpty())

        val ep1Shots = listOf(
            StoryboardShot("a1", "ep1", "p1", 1, ShotScale.CU, CameraMovement.PUSH_IN, emptyList(), "画面1", "台词一", durationSeconds = 5),
            StoryboardShot("a2", "ep1", "p1", 2, ShotScale.MS, CameraMovement.FIXED, emptyList(), "画面2", "台词二", durationSeconds = 4)
        )
        val ep2Shots = listOf(
            StoryboardShot("b1", "ep2", "p1", 1, ShotScale.WS, CameraMovement.PULL_OUT, emptyList(), "画面3", "", durationSeconds = 6)
        )
        val projectEstimate = ProductionCostEstimator.estimateProject(
            episodeShots = mapOf("ep1" to ep1Shots, "ep2" to ep2Shots),
            videoProvider = VideoProviderType.HAILUO,
            imageProvider = ImageProviderType.OPENAI_COMPAT,
            ttsProvider = TtsProviderType.DASHSCOPE_COSYVOICE,
            lipSyncProvider = LipSyncProviderType.FAL_LATENTSYNC
        )

        assertEquals(2, projectEstimate.episodeCount)
        assertEquals(3, projectEstimate.shotCount)
        assertEquals(3, projectEstimate.pendingVideoShots)
        // Hailuo bills each 5s, 4s and 6s submission at its 6-second tier.
        assertEquals(18, projectEstimate.totalVideoSeconds)
        assertEquals(3, projectEstimate.estimatedImageCalls)
        assertEquals("台词一".length + "台词二".length, projectEstimate.estimatedTtsChars)
        assertEquals(2, projectEstimate.estimatedLipSyncShots)
        assertTrue(projectEstimate.estimatedCostCny > 0.0)
        assertTrue(projectEstimate.breakdown.any { it.contains("2集") })
    }

    @Test
    fun `voice alignment bills a new Hailuo tier except for locked and already submitted shots`() {
        val audio = File(testRootDir, "voice.wav").apply { writeText("audio") }
        val video = File(testRootDir, "ready.mp4").apply { writeBytes(com.huangguo.drama.testutil.mp4HeaderFixture()) }
        val ready = StoryboardShot("s", "e", "p", 1, visualPrompt = "长镜头", dialogue = "回答我",
            providerId = VideoProviderType.HAILUO.id, durationSeconds = 5, status = ShotStatus.COMPLETED,
            localVideoPath = video.absolutePath, localAudioPath = audio.absolutePath, audioDurationMs = 8100L)
        fun price(shot: StoryboardShot, locked: Boolean = false) = ProductionCostEstimator.estimateEpisode(
            listOf(shot), VideoProviderType.HAILUO, ImageProviderType.LOCAL_KEYFRAME,
            TtsProviderType.LOCAL_SYNTH_TTS, LipSyncProviderType.DISABLED,
            lockedShotIds = if (locked) setOf(shot.id) else emptySet())
        assertEquals(10, price(ready).totalVideoSeconds)
        assertEquals(4.0, price(ready).estimatedCostCny, 0.001)
        assertEquals(0, price(ready, locked = true).pendingVideoShots)
        assertEquals(0, price(ready.copy(audioDurationMs = 5000L)).pendingVideoShots)
        val polling = price(ready.copy(status = ShotStatus.POLLING, remoteTaskId = "accepted"))
        assertEquals(6, polling.totalVideoSeconds)
        assertEquals(0, polling.estimatedImageCalls)
        assertEquals(0.0, polling.estimatedCostCny, 0.001)
    }

    @Test
    fun `book and episode estimates agree when lip sync is enabled or exported voice goes missing`() {
        val project = com.huangguo.drama.domain.model.DramaProject("p", "剧名", DramaGenre.GOD_OF_WAR, "故事")
        val audio = File(testRootDir, "dub.wav").apply { writeText("audio") }
        val video = File(testRootDir, "movie.mp4").apply { writeBytes(com.huangguo.drama.testutil.mp4HeaderFixture()) }
        val ep = Episode("e", project.id, 1, "章名", "情节", exportedVideoPath = video.absolutePath, exportedAt = 20L)
        val shot = StoryboardShot("s", ep.id, project.id, 1, visualPrompt = "近景", dialogue = "等我", scale = ShotScale.CU,
            localAudioPath = audio.absolutePath, localVideoPath = video.absolutePath, status = ShotStatus.COMPLETED, updatedAt = 10L)
        fun book(enabled: Boolean) = ProductionCostEstimator.estimateBookRemainingCost(
            project, listOf(ep), listOf(shot), videoConfig = VideoModelConfig(providerType = VideoProviderType.HAILUO),
            imageConfig = ImageModelConfig(), ttsConfig = TtsModelConfig(providerType = TtsProviderType.MINIMAX_TTS),
            lipSyncConfig = LipSyncModelConfig(providerType = LipSyncProviderType.FAL_LATENTSYNC), includeLipSync = enabled)
        fun single(enabled: Boolean) = ProductionCostEstimator.estimateEpisode(listOf(shot), VideoProviderType.HAILUO,
            ImageProviderType.LOCAL_KEYFRAME, TtsProviderType.MINIMAX_TTS, LipSyncProviderType.FAL_LATENTSYNC, enabled)
        assertEquals(0, book(false).episodeCount)
        assertEquals(1, book(true).estimatedLipSyncShots)
        assertEquals(single(true).estimatedCostCny, book(true).estimatedCostCny, 0.001)
        assertTrue(audio.delete())
        assertEquals(1, book(false).episodeCount)
        assertEquals(shot.dialogue.length, book(false).estimatedTtsChars)
        assertEquals(0, book(false).estimatedLipSyncShots)
        assertEquals(single(true).estimatedTtsChars, book(true).estimatedTtsChars)
        assertEquals(0, book(true).pendingVideoShots)
    }

    @Test
    fun `repository estimateEpisodeProductionCost reflects configured commercial providers`() = runTest {
        val configStore = SecureConfigStore(context)
        configStore.setActiveDefaultProvider(VideoProviderType.SEEDANCE.id)
        configStore.saveImageConfig(ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT))
        configStore.saveTtsConfig(TtsModelConfig(providerType = TtsProviderType.FISH_SPEECH))
        configStore.saveLipSyncConfig(LipSyncModelConfig(providerType = LipSyncProviderType.FAL_LATENTSYNC))

        val repo = buildRepository(configStore = configStore)
        val project = repo.createProject("商业估算测试", DramaGenre.GOD_OF_WAR, "逆袭", "写实", VideoProviderType.SEEDANCE.id)
        val ep = Episode("ep_est_1", project.id, 1, "第1集", "开篇")
        db.dramaDao().upsertEpisode(ep.toEntity())
        repo.saveShot(
            StoryboardShot(
                id = "shot_est_1",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                scale = ShotScale.CU,
                visualPrompt = "霓虹雨夜特写",
                dialogue = "这一战，只许胜不许败。",
                durationSeconds = 5,
                providerId = VideoProviderType.SEEDANCE.id
            )
        )

        val estimate = repo.estimateEpisodeProductionCost(ep.id)
        assertEquals(1, estimate.shotCount)
        assertEquals(1, estimate.pendingVideoShots)
        assertEquals(1, estimate.estimatedLipSyncShots)
        assertTrue(estimate.estimatedCostCny > 0.0)
        assertEquals(VideoProviderType.SEEDANCE.shortBadge, estimate.providerLabel)
    }

    @Test
    fun `exportProjectBackupJson and importProjectBackupJson round-trip remaps all IDs cleanly`() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()

        val project = repo.createProject("备份测试短剧", DramaGenre.ANCIENT_MYSTERY, "悬疑探案", "古风电影感", VideoProviderType.LOCAL_DEMO.id)
        val char1 = CharacterAsset("char_orig_1", project.id, "沈砚", "男主", "冷峻捕快", "玄色飞鱼服")
        val char2 = CharacterAsset("char_orig_2", project.id, "云昭", "女主", "机敏仵作", "素青长裙")
        repo.saveCharacter(char1)
        repo.saveCharacter(char2)

        val scene1 = SceneAsset("scene_orig_1", project.id, "大理寺夜审堂", "烛火摇曳古堂", "暖暗对比")
        repo.saveScene(scene1)

        val ep1 = Episode("ep_orig_1", project.id, 1, "第1集：雨夜奇案", "开篇悬案", "凶手竟在堂中")
        val ep2 = Episode("ep_orig_2", project.id, 2, "第2集：密室反转", "深入调查", "真凶现身")
        dao.upsertEpisodes(listOf(ep1.toEntity(), ep2.toEntity()))

        val shot1 = StoryboardShot(
            id = "shot_orig_1",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 1,
            scale = ShotScale.CU,
            characterIds = listOf(char1.id, char2.id),
            sceneId = scene1.id,
            visualPrompt = "沈砚举灯审视线索",
            dialogue = "凶手就在我们中间。",
            durationSeconds = 5
        )
        val shot2 = StoryboardShot(
            id = "shot_orig_2",
            episodeId = ep2.id,
            projectId = project.id,
            shotIndex = 1,
            scale = ShotScale.MS,
            characterIds = listOf(char2.id),
            sceneId = scene1.id,
            visualPrompt = "云昭发现密室机关",
            dialogue = "你看这道划痕。",
            durationSeconds = 6
        )
        dao.upsertShots(listOf(shot1.toEntity(), shot2.toEntity()))

        val take1 = ShotTake(
            id = "take_orig_1",
            shotId = shot1.id,
            projectId = project.id,
            providerId = VideoProviderType.LOCAL_DEMO.id,
            modelName = "local-v1",
            localVideoPath = "/tmp/take1.mp4",
            isSelected = true
        )
        dao.upsertShotTake(take1.toEntity())

        val backupDir = File(testRootDir, "custom_backups")
        val exportResult = repo.exportProjectBackupJson(project.id, backupDir)
        assertTrue(exportResult.isSuccess)
        val summary = exportResult.getOrThrow()
        assertEquals(project.id, summary.projectId)
        assertEquals(project.title, summary.projectTitle)
        assertEquals(2, summary.episodeCount)
        assertEquals(2, summary.characterCount)
        assertEquals(1, summary.sceneCount)
        assertEquals(2, summary.shotCount)

        val backupFile = File(summary.filePath)
        assertTrue(backupFile.exists())
        assertTrue(backupFile.readText().contains("\"schemaVersion\": 1"))
        assertFalse(File("${summary.filePath}.tmp").exists())

        val importResult = repo.importProjectBackupJson(backupFile)
        assertTrue(importResult.isSuccess)
        val importedProject = importResult.getOrThrow()

        assertNotEquals(project.id, importedProject.id)
        assertEquals(project.title, importedProject.title)

        // Original project remains intact
        assertEquals(project.title, dao.getProject(project.id)?.title)
        assertEquals(2, dao.getProjectEpisodes(project.id).size)

        // Imported entities have remapped non-colliding IDs and intact relations
        val importedChars = dao.getCharacters(importedProject.id).map { it.toDomain() }
        val importedScenes = dao.getScenes(importedProject.id).map { it.toDomain() }
        val importedEpisodes = dao.getProjectEpisodes(importedProject.id).map { it.toDomain() }
        val importedShots = dao.getProjectShots(importedProject.id).map { it.toDomain() }
        val importedTakes = dao.getProjectTakes(importedProject.id).map { it.toDomain() }

        assertEquals(2, importedChars.size)
        assertEquals(1, importedScenes.size)
        assertEquals(2, importedEpisodes.size)
        assertEquals(2, importedShots.size)
        assertEquals(1, importedTakes.size)

        val importedCharIds = importedChars.map { it.id }.toSet()
        val importedSceneIds = importedScenes.map { it.id }.toSet()
        val importedEpisodeIds = importedEpisodes.map { it.id }.toSet()
        val importedShotIds = importedShots.map { it.id }.toSet()

        assertFalse(char1.id in importedCharIds)
        assertFalse(scene1.id in importedSceneIds)
        assertFalse(ep1.id in importedEpisodeIds)
        assertFalse(shot1.id in importedShotIds)
        assertNotEquals(take1.id, importedTakes.first().id)

        importedShots.forEach { s ->
            assertEquals(importedProject.id, s.projectId)
            assertTrue(s.episodeId in importedEpisodeIds)
            assertTrue(s.sceneId in importedSceneIds)
            assertTrue(s.characterIds.isNotEmpty())
            assertTrue(s.characterIds.all { it in importedCharIds })
        }

        val importedTake = importedTakes.first()
        assertEquals(importedProject.id, importedTake.projectId)
        assertTrue(importedTake.shotId in importedShotIds)
    }

    @Test
    fun `importProjectBackupJson fails cleanly for missing file or corrupted JSON`() = runTest {
        val repo = buildRepository()

        val missingResult = repo.importProjectBackupJson(File(testRootDir, "does_not_exist.json"))
        assertTrue(missingResult.isFailure)

        val corruptedFile = File(testRootDir, "corrupted.json").apply {
            writeText("{ this is not valid json !!!", Charsets.UTF_8)
        }
        val corruptedResult = repo.importProjectBackupJson(corruptedFile)
        assertTrue(corruptedResult.isFailure)

        val emptyFile = File(testRootDir, "empty.json").apply {
            writeText("   ", Charsets.UTF_8)
        }
        val emptyResult = repo.importProjectBackupJson(emptyFile)
        assertTrue(emptyResult.isFailure)
    }

    @Test
    fun `retryFailedShotsInEpisode retries only FAILED shots and handles zero failed shots`() = runTest {
        val shotsDir = File(testRootDir, "retry_shots").apply { mkdirs() }
        val adapter = FakeInstantLocalAdapter(shotsDir)
        val repo = buildRepository(localAdapter = adapter)
        val dao = db.dramaDao()

        val project = repo.createProject("失败重试测试", DramaGenre.CYBER_SCI_FI, "赛博追击", "冷青霓虹", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode("ep_retry_1", project.id, 1, "第1集", "追击")
        dao.upsertEpisode(ep.toEntity())

        val doneFile = File(shotsDir, "done_s1.mp4").apply { writeBytes(ByteArray(2048) { 1 }) }
        dao.upsertShots(
            listOf(
                StoryboardShot(
                    id = "shot_r1",
                    episodeId = ep.id,
                    projectId = project.id,
                    shotIndex = 1,
                    visualPrompt = "已完成镜",
                    dialogue = "已完成",
                    status = ShotStatus.COMPLETED,
                    localVideoPath = doneFile.absolutePath,
                    providerId = VideoProviderType.LOCAL_DEMO.id
                ).toEntity(),
                StoryboardShot(
                    id = "shot_r2",
                    episodeId = ep.id,
                    projectId = project.id,
                    shotIndex = 2,
                    visualPrompt = "失败镜A",
                    dialogue = "重试A",
                    status = ShotStatus.FAILED,
                    errorMessage = "网络超时",
                    providerId = VideoProviderType.LOCAL_DEMO.id
                ).toEntity(),
                StoryboardShot(
                    id = "shot_r3",
                    episodeId = ep.id,
                    projectId = project.id,
                    shotIndex = 3,
                    visualPrompt = "草稿镜",
                    dialogue = "草稿",
                    status = ShotStatus.DRAFT,
                    providerId = VideoProviderType.LOCAL_DEMO.id
                ).toEntity(),
                StoryboardShot(
                    id = "shot_r4",
                    episodeId = ep.id,
                    projectId = project.id,
                    shotIndex = 4,
                    visualPrompt = "失败镜B",
                    dialogue = "重试B",
                    status = ShotStatus.FAILED,
                    errorMessage = "503",
                    providerId = VideoProviderType.LOCAL_DEMO.id
                ).toEntity()
            )
        )

        repo.toggleShotLocked("shot_r2")
        repo.toggleShotLocked("shot_r4")
        val locked = repo.retryFailedShotsInEpisode(ep.id)
        assertTrue(locked.exceptionOrNull()?.message.orEmpty().contains("锁定"))
        assertTrue(adapter.submittedShotIds.isEmpty())
        repo.toggleShotLocked("shot_r2")
        repo.toggleShotLocked("shot_r4")
        val retryRes = repo.retryFailedShotsInEpisode(ep.id)
        assertTrue(retryRes.isSuccess)
        assertEquals(2, retryRes.getOrThrow())
        assertEquals(listOf("shot_r2", "shot_r4"), adapter.submittedShotIds)
        assertEquals(ShotStatus.COMPLETED, dao.getShot("shot_r2")?.toDomain()?.status)
        assertEquals(ShotStatus.COMPLETED, dao.getShot("shot_r4")?.toDomain()?.status)
        assertEquals(ShotStatus.DRAFT, dao.getShot("shot_r3")?.toDomain()?.status)

        // Second call when no failed shots remain returns 0 and makes no new submissions
        adapter.submittedShotIds.clear()
        val zeroRetryRes = repo.retryFailedShotsInEpisode(ep.id)
        assertTrue(zeroRetryRes.isSuccess)
        assertEquals(0, zeroRetryRes.getOrThrow())
        assertTrue(adapter.submittedShotIds.isEmpty())

        // Missing episode fails cleanly
        val missingEpRes = repo.retryFailedShotsInEpisode("non_existent_ep")
        assertTrue(missingEpRes.isFailure)
    }

    private class FakeInstantLocalAdapter(
        private val shotsDir: File
    ) : VideoModelAdapter {
        override val providerType: VideoProviderType = VideoProviderType.LOCAL_DEMO
        val submittedShotIds = mutableListOf<String>()

        override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
            ConnectionTestResult(true, 200, "ok", 1L)

        override suspend fun submitTask(
            config: VideoModelConfig,
            request: VideoGenerationRequest
        ): VideoTaskSubmission {
            submittedShotIds.add(request.shotId)
            if (!shotsDir.exists()) shotsDir.mkdirs()
            val outFile = File(shotsDir, "fake_${request.shotId}_${System.currentTimeMillis()}.mp4")
            outFile.writeBytes(com.huangguo.drama.testutil.mp4HeaderFixture(2048))
            return VideoTaskSubmission(
                taskId = "fake_task_${request.shotId}",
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
    }
}
