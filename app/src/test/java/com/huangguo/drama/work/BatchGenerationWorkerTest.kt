package com.huangguo.drama.work

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.ListenableWorker
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.AutoProductionSummary
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.CancellationException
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BatchGenerationWorkerTest {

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
        testRootDir = File(context.cacheDir, "worker_repo_test_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        db.close()
        testRootDir.deleteRecursively()
    }

    private fun buildRepository(): DramaRepository {
        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val theaterCacheDir = File(testRootDir, "theater_cache").apply { mkdirs() }
        val exportsDir = File(testRootDir, "exports").apply { mkdirs() }
        val keyframesDir = File(testRootDir, "keyframes").apply { mkdirs() }
        val audioDir = File(testRootDir, "audio").apply { mkdirs() }

        val okHttpClient = OkHttpClient()
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val configStore = SecureConfigStore(context)
        val dummyAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.LOCAL_DEMO

            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission = VideoTaskSubmission("task_${request.shotId}")

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.SUCCEEDED,
                progressPercent = 100
            )

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "OK", 1L)
        }

        val registry = VideoModelAdapterRegistry(listOf(dummyAdapter))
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
            synthesizer = LocalDramaVideoSynthesizer(),
            episodeAssembler = EpisodeVideoAssembler(context),
            theaterCacheDir = theaterCacheDir,
            exportsDir = exportsDir,
            keyframesDir = keyframesDir,
            audioDir = audioDir
        )
    }

    @Test
    fun `executeBatchWork covers success retry on all failures and missing episodeId failure`() = runTest {
        val missingResult = BatchGenerationWorker.executeBatchWork(
            episodeId = "  ",
            runAttemptCount = 0,
            generator = { 1 to 0 }
        )
        assertTrue(missingResult is ListenableWorker.Result.Failure)
        assertEquals(
            "missing_episode_id",
            (missingResult as ListenableWorker.Result.Failure).outputData
                .getString(BatchGenerationWorker.KEY_ERROR_MESSAGE)
        )

        val empty = BatchGenerationWorker.executeBatchWork("ep_empty", 0) { 0 to 0 }
        assertTrue(empty is ListenableWorker.Result.Failure)
        val complete = BatchGenerationWorker.executeBatchWork("ep_ok", 0) { 2 to 0 }
        assertTrue(complete is ListenableWorker.Result.Success)

        val progressEvents = mutableListOf<Data>()
        val successResult = BatchGenerationWorker.executeBatchWork(
            episodeId = "ep_batch_ok",
            runAttemptCount = 0,
            onProgress = { progressEvents += it },
            generator = { 4 to 1 }
        )
        assertTrue("部分分镜失败不得标记为成功", successResult is ListenableWorker.Result.Failure)
        val successData = (successResult as ListenableWorker.Result.Failure).outputData
        assertEquals("ep_batch_ok", successData.getString(BatchGenerationWorker.KEY_EPISODE_ID))
        assertEquals("partial_shot_failure", successData.getString(BatchGenerationWorker.KEY_ERROR_MESSAGE))
        assertEquals(4, successData.getInt(BatchGenerationWorker.KEY_OK_COUNT, -1))
        assertEquals(1, successData.getInt(BatchGenerationWorker.KEY_FAIL_COUNT, -1))
        assertEquals(1, progressEvents.size)
        assertEquals(
            BatchGenerationWorker.STAGE_RUNNING,
            progressEvents.first().getString(BatchGenerationWorker.KEY_STAGE)
        )

        val retryResult = BatchGenerationWorker.executeBatchWork(
            episodeId = "ep_batch_fail",
            runAttemptCount = 0,
            generator = { 0 to 3 }
        )
        assertTrue(retryResult is ListenableWorker.Result.Retry)

        val finalFailResult = BatchGenerationWorker.executeBatchWork(
            episodeId = "ep_batch_fail",
            runAttemptCount = BatchGenerationWorker.MAX_RETRY_ATTEMPTS,
            generator = { 0 to 3 }
        )
        assertTrue(finalFailResult is ListenableWorker.Result.Failure)
        assertEquals(
            "all_shots_failed",
            (finalFailResult as ListenableWorker.Result.Failure).outputData
                .getString(BatchGenerationWorker.KEY_ERROR_MESSAGE)
        )
    }

    @Test
    fun `executeAutoProduceWork reports progress returns exported path and handles retry or failure`() = runTest {
        val missingIdResult = BatchGenerationWorker.executeAutoProduceWork(
            episodeId = null,
            runAttemptCount = 0,
            producer = { _, _, _, _ -> Result.failure(IllegalStateException("unreachable")) }
        )
        assertTrue(missingIdResult is ListenableWorker.Result.Failure)
        assertEquals(
            "missing_episode_id",
            (missingIdResult as ListenableWorker.Result.Failure).outputData
                .getString(BatchGenerationWorker.KEY_ERROR_MESSAGE)
        )

        val progressEvents = mutableListOf<Data>()
        val exportedFilePath = "/storage/emulated/0/Movies/ep_auto_1.mp4"
        val successResult = BatchGenerationWorker.executeAutoProduceWork(
            episodeId = "ep_auto_1",
            burnSubtitles = true,
            enableLipSync = true,
            runAttemptCount = 0,
            onProgress = { progressEvents += it },
            producer = { id, burn, lipSync, reportStepProgress ->
                assertEquals("ep_auto_1", id)
                assertTrue(burn)
                assertTrue(lipSync)
                reportStepProgress("生成配音与关键帧", 35)
                reportStepProgress("合成单集 MP4", 85)
                Result.success(
                    AutoProductionSummary(
                        totalShots = 3,
                        audioGenerated = 3,
                        keyframesReady = 3,
                        videosSucceeded = 3,
                        videosFailed = 0,
                        exportedVideoPath = exportedFilePath,
                        lipSyncedShots = 2
                    )
                )
            }
        )
        assertTrue(successResult is ListenableWorker.Result.Success)
        val outputData = (successResult as ListenableWorker.Result.Success).outputData
        assertEquals(exportedFilePath, outputData.getString(BatchGenerationWorker.KEY_EXPORTED_PATH))
        assertEquals(100, outputData.getInt(BatchGenerationWorker.KEY_PROGRESS_PERCENT, -1))
        assertEquals(BatchGenerationWorker.STAGE_COMPLETED, outputData.getString(BatchGenerationWorker.KEY_STAGE))
        assertEquals(3, outputData.getInt(BatchGenerationWorker.KEY_OK_COUNT, -1))
        assertEquals(0, outputData.getInt(BatchGenerationWorker.KEY_FAIL_COUNT, -1))
        assertEquals(3, progressEvents.size)
        assertEquals(0, progressEvents[0].getInt(BatchGenerationWorker.KEY_PROGRESS_PERCENT, -1))
        assertEquals(35, progressEvents[1].getInt(BatchGenerationWorker.KEY_PROGRESS_PERCENT, -1))
        assertEquals("生成配音与关键帧", progressEvents[1].getString(BatchGenerationWorker.KEY_STAGE))
        assertEquals(85, progressEvents[2].getInt(BatchGenerationWorker.KEY_PROGRESS_PERCENT, -1))

        val retryOnFailure = BatchGenerationWorker.executeAutoProduceWork(
            episodeId = "ep_auto_fail",
            runAttemptCount = 1,
            producer = { _, _, _, _ -> Result.failure(IllegalStateException("tts timeout")) }
        )
        assertTrue(retryOnFailure is ListenableWorker.Result.Retry)

        val failAtMaxAttempt = BatchGenerationWorker.executeAutoProduceWork(
            episodeId = "ep_auto_fail",
            runAttemptCount = BatchGenerationWorker.MAX_RETRY_ATTEMPTS,
            producer = { _, _, _, _ -> Result.failure(IllegalStateException("tts timeout")) }
        )
        assertTrue(failAtMaxAttempt is ListenableWorker.Result.Failure)
        assertEquals(
            "tts timeout",
            (failAtMaxAttempt as ListenableWorker.Result.Failure).outputData
                .getString(BatchGenerationWorker.KEY_ERROR_MESSAGE)
        )

        try {
            BatchGenerationWorker.executeAutoProduceWork(
                episodeId = "ep_auto_cancel",
                runAttemptCount = 0,
                producer = { _, _, _, _ -> throw CancellationException("cancelled") }
            )
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }
    }

    @Test
    fun `battery telemetry never retries or blocks generation`() {
        assertTrue(BatchGenerationWorker.isBatteryLevelSafe(level = 19, scale = 100, charging = false))
        assertTrue(BatchGenerationWorker.isBatteryLevelSafe(level = 20, scale = 100, charging = false))
        assertTrue(BatchGenerationWorker.isBatteryLevelSafe(level = 5, scale = 100, charging = true))
        assertTrue(BatchGenerationWorker.isBatteryLevelSafe(level = -1, scale = 100, charging = false))
        assertTrue(BatchGenerationWorker.isBatteryLevelSafe(level = 50, scale = 0, charging = false))
        assertTrue(BatchGenerationWorker.isBatteryLevelSafe(level = 1, scale = 10, charging = false))
        assertTrue(
            BatchGenerationWorker.hasSafeBatteryForGeneration(
                context,
                BackgroundWorkPolicy(
                    network = BackgroundNetworkPolicy.UNMETERED_ONLY,
                    requireCharging = true,
                    requireBatteryNotLow = true,
                    minBatteryPercent = 95
                )
            )
        )
    }

    @Test
    fun `updateShotLastFrame updates lastFrameUrl in Room and returns null for missing shot`() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "尾帧更新测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "尾帧更新测试",
            visualStyle = "写实竖屏",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val ep = Episode(
            id = "ep_lf_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集",
            synopsis = "开篇"
        )
        db.dramaDao().upsertEpisode(ep.toEntity())
        val shot = StoryboardShot(
            id = "shot_lf_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "男主转身特写",
            dialogue = "「游戏结束了。」",
            updatedAt = 100L
        )
        db.dramaDao().upsertShot(shot.toEntity())

        assertNull(repo.updateShotLastFrame("missing_shot_id", "https://example.com/last.png"))

        val updated = repo.updateShotLastFrame("shot_lf_1", "  https://example.com/last_frame.png  ")
        assertNotNull(updated)
        assertEquals("https://example.com/last_frame.png", updated!!.lastFrameUrl)
        assertTrue(updated.updatedAt >= 100L)

        val persisted = db.dramaDao().getShot("shot_lf_1")?.toDomain()
        assertNotNull(persisted)
        assertEquals("https://example.com/last_frame.png", persisted!!.lastFrameUrl)
    }

    @Test
    fun `importNovelAndSplitEpisodes persists episodes shots and deduplicates assets in Room`() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "长小说拆解测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "豪门赘婿隐忍三年后亮出底牌",
            visualStyle = "电影级暖金对比",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )

        val existingEp = Episode(
            id = "ep_existing_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集：前情提要",
            synopsis = "主角隐忍"
        )
        db.dramaDao().upsertEpisode(existingEp.toEntity())

        val existingChar = CharacterAsset(
            id = "char_existing_1",
            projectId = project.id,
            name = "林渊",
            roleTag = "男主",
            appearancePrompt = "冷峻青年",
            wardrobePrompt = "黑色风衣"
        )
        repo.saveCharacter(existingChar)

        val existingScene = SceneAsset(
            id = "scene_existing_1",
            projectId = project.id,
            name = "暴雨天台",
            environmentPrompt = "霓虹雨夜天台"
        )
        repo.saveScene(existingScene)

        val novelText = """
            第一章：暴雨之夜，林渊独自站在天台边缘，身后传来沉重的脚步声。
            第二章：宴会大厅灯光骤灭，黑金令牌在大屏幕上亮起，全场瞬间鸦雀无声。
            第三章：苏晚晴撕毁婚书，众人这才知道林渊才是幕后真正的掌舵人。
        """.trimIndent()

        val result = repo.importNovelAndSplitEpisodes(
            projectId = project.id,
            novelText = novelText,
            targetEpisodeCount = 2
        )
        assertTrue(result.isSuccess)
        val createdEpisodes = result.getOrThrow()
        assertEquals(2, createdEpisodes.size)
        assertEquals(2, createdEpisodes[0].episodeNumber)
        assertEquals(3, createdEpisodes[1].episodeNumber)

        val allPersistedEpisodes = db.dramaDao().getProjectEpisodes(project.id)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        assertEquals(3, allPersistedEpisodes.size)
        assertEquals(listOf(1, 2, 3), allPersistedEpisodes.map { it.episodeNumber })

        val ep2Shots = db.dramaDao().getEpisodeShots(createdEpisodes[0].id).map { it.toDomain() }
        val ep3Shots = db.dramaDao().getEpisodeShots(createdEpisodes[1].id).map { it.toDomain() }
        assertTrue(ep2Shots.isNotEmpty())
        assertTrue(ep3Shots.isNotEmpty())
        assertTrue(ep2Shots.all { it.projectId == project.id && it.episodeId == createdEpisodes[0].id })
        assertTrue(ep3Shots.all { it.projectId == project.id && it.episodeId == createdEpisodes[1].id })

        val persistedChars = db.dramaDao().getCharacters(project.id).map { it.toDomain() }
        val linYuanCount = persistedChars.count { it.name.trim() == "林渊" }
        assertEquals(1, linYuanCount)
    }
}
