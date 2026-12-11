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
import com.huangguo.drama.data.remote.LipSyncService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.ProviderCircuitBreaker
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.TheaterEpisodeItem
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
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
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Wave13RepoConcurrencyAndRecoveryTest {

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
        testRootDir = File(context.cacheDir, "wave13_repo_${UUID.randomUUID().toString().take(8)}").apply {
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

    private fun buildRepository(subDir: String = "repo"): DramaRepository {
        val root = File(testRootDir, subDir).apply { mkdirs() }
        val exportsDir = File(root, "exports").apply { mkdirs() }
        val shotsDir = File(root, "shots").apply { mkdirs() }
        val keyframesDir = File(root, "keyframes").apply { mkdirs() }
        val audioDir = File(root, "audio").apply { mkdirs() }
        val theaterCacheDir = File(root, "theater").apply { mkdirs() }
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
                immediateVideoUrl = ""
            )

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.SUCCEEDED,
                progressPercent = 100
            )

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "ok", 10L)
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
            cloudTtsService = CloudTtsService(okHttpClient, audioDir),
            lipSyncService = LipSyncService(httpSupport, shotsDir),
            keyframesDir = keyframesDir,
            audioDir = audioDir,
            httpSupport = httpSupport
        )
    }

    @Test
    fun `recoverOrphanedInFlightShots resets SUBMITTING and DOWNLOADING while preserving COMPLETED and FAILED`() = runTest {
        val repo = buildRepository("recovery")
        val project = repo.createProject(
            title = "恢复测试项目",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "验证启动恢复",
            visualStyle = "电影写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val epId = "ep_recovery_1"
        db.dramaDao().upsertEpisode(
            Episode(
                id = epId,
                projectId = project.id,
                episodeNumber = 1,
                title = "第1集",
                synopsis = "恢复测试剧情"
            ).toEntity()
        )

        val submittingShot = StoryboardShot(
            id = "shot_submitting",
            episodeId = epId,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "雨夜街头",
            dialogue = "",
            status = ShotStatus.SUBMITTING,
            progressPercent = 15
        )
        val downloadingWithTask = StoryboardShot(
            id = "shot_downloading_with_task",
            episodeId = epId,
            projectId = project.id,
            shotIndex = 2,
            visualPrompt = "霓虹巷口",
            dialogue = "",
            status = ShotStatus.DOWNLOADING,
            progressPercent = 85,
            remoteTaskId = "remote_task_99"
        )
        val downloadingBlankTask = StoryboardShot(
            id = "shot_downloading_blank",
            episodeId = epId,
            projectId = project.id,
            shotIndex = 3,
            visualPrompt = "楼顶对峙",
            dialogue = "",
            status = ShotStatus.DOWNLOADING,
            progressPercent = 70,
            remoteTaskId = "   "
        )
        val completedShot = StoryboardShot(
            id = "shot_completed",
            episodeId = epId,
            projectId = project.id,
            shotIndex = 4,
            visualPrompt = "片尾远景",
            dialogue = "",
            status = ShotStatus.COMPLETED,
            progressPercent = 100
        )
        val failedShot = StoryboardShot(
            id = "shot_failed",
            episodeId = epId,
            projectId = project.id,
            shotIndex = 5,
            visualPrompt = "失败镜头",
            dialogue = "",
            status = ShotStatus.FAILED,
            errorMessage = "timeout"
        )

        db.dramaDao().upsertShots(
            listOf(
                submittingShot,
                downloadingWithTask,
                downloadingBlankTask,
                completedShot,
                failedShot
            ).map { it.toEntity() }
        )

        val recoveredCount = repo.recoverOrphanedInFlightShots()
        assertEquals(3, recoveredCount)

        val afterSubmitting = checkNotNull(db.dramaDao().getShot(submittingShot.id))
        val afterDownloadingTask = checkNotNull(db.dramaDao().getShot(downloadingWithTask.id))
        val afterDownloadingBlank = checkNotNull(db.dramaDao().getShot(downloadingBlankTask.id))
        val afterCompleted = checkNotNull(db.dramaDao().getShot(completedShot.id))
        val afterFailed = checkNotNull(db.dramaDao().getShot(failedShot.id))

        assertEquals(ShotStatus.DRAFT.name, afterSubmitting.statusName)
        assertEquals(0, afterSubmitting.progressPercent)

        assertEquals(ShotStatus.POLLING.name, afterDownloadingTask.statusName)
        assertEquals("remote_task_99", afterDownloadingTask.remoteTaskId)

        assertEquals(ShotStatus.DRAFT.name, afterDownloadingBlank.statusName)
        assertEquals(0, afterDownloadingBlank.progressPercent)

        assertEquals(ShotStatus.COMPLETED.name, afterCompleted.statusName)
        assertEquals(100, afterCompleted.progressPercent)

        assertEquals(ShotStatus.FAILED.name, afterFailed.statusName)
        assertEquals("timeout", afterFailed.errorMessage)

        // Idempotency check
        assertEquals(0, repo.recoverOrphanedInFlightShots())
    }

    @Test
    fun `cached getLockedShotIds and toggleShotLocked stay consistent under concurrency and across instances`() = runTest {
        val repo = buildRepository("locked_cache")
        assertTrue(repo.getLockedShotIds().isEmpty())
        assertFalse(repo.isShotLocked("shot_0"))

        val ids = (1..12).map { "shot_lock_$it" }
        coroutineScope {
            val jobs = ids.map { id ->
                async(Dispatchers.Default) {
                    val locked = repo.toggleShotLocked(id)
                    assertTrue(locked)
                    // Concurrent reads should never throw or observe corruption
                    repo.getLockedShotIds()
                }
            }
            jobs.awaitAll()
        }

        assertEquals(ids.toSet(), repo.getLockedShotIds())
        ids.forEach { id -> assertTrue(repo.isShotLocked(id)) }

        // Unlock half of them concurrently
        val toUnlock = ids.take(6)
        coroutineScope {
            toUnlock.map { id ->
                async(Dispatchers.Default) {
                    assertFalse(repo.toggleShotLocked(id))
                }
            }.awaitAll()
        }

        val expectedRemaining = ids.drop(6).toSet()
        assertEquals(expectedRemaining, repo.getLockedShotIds())
        toUnlock.forEach { assertFalse(repo.isShotLocked(it)) }
        expectedRemaining.forEach { assertTrue(repo.isShotLocked(it)) }

        // New repository instance pointing at same directory sees exact persisted state
        val secondRepo = buildRepository("locked_cache")
        assertEquals(expectedRemaining, secondRepo.getLockedShotIds())
    }

    @Test
    fun `replaceEpisodeShotsAtomically and concurrent shot mutations preserve consistent shotIndex`() = runTest {
        val repo = buildRepository("atomic_shots")
        val project = repo.createProject(
            title = "并发分镜测试",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "原子替换与并发插入",
            visualStyle = "赛博霓虹",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val epId = "ep_atomic_1"
        db.dramaDao().upsertEpisode(
            Episode(
                id = epId,
                projectId = project.id,
                episodeNumber = 1,
                title = "第1集",
                synopsis = "原子替换测试"
            ).toEntity()
        )

        val initialShots = listOf(
            StoryboardShot(
                id = "s_old_1",
                episodeId = epId,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "旧1",
                dialogue = ""
            ),
            StoryboardShot(
                id = "s_old_2",
                episodeId = epId,
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "旧2",
                dialogue = ""
            ),
            StoryboardShot(
                id = "s_keep",
                episodeId = epId,
                projectId = project.id,
                shotIndex = 3,
                visualPrompt = "保留",
                dialogue = ""
            )
        )
        db.dramaDao().upsertShots(initialShots.map { it.toEntity() })

        val replacementTargets = listOf(
            StoryboardShot(
                id = "s_keep",
                episodeId = "wrong_ep",
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "更新保留",
                dialogue = ""
            ),
            StoryboardShot(
                id = "s_new_2",
                episodeId = epId,
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "新2",
                dialogue = ""
            )
        )
        repo.replaceEpisodeShotsAtomically(epId, replacementTargets)

        val afterReplace = db.dramaDao().getEpisodeShots(epId).sortedBy { it.shotIndex }
        assertEquals(listOf("s_keep", "s_new_2"), afterReplace.map { it.id })
        assertEquals(listOf(epId, epId), afterReplace.map { it.episodeId })
        assertEquals(listOf(1, 2), afterReplace.map { it.shotIndex })

        // Concurrent inserts on the same episode must produce contiguous 1..N shotIndex values
        coroutineScope {
            (1..6).map { i ->
                async(Dispatchers.Default) {
                    val result = repo.insertStoryboardShot(
                        episodeId = epId,
                        afterShotNumber = 1,
                        visualPrompt = "并发插入_$i"
                    )
                    assertTrue(result.isSuccess)
                }
            }.awaitAll()
        }

        val afterInserts = db.dramaDao().getEpisodeShots(epId).sortedBy { it.shotIndex }
        assertEquals(8, afterInserts.size)
        assertEquals((1..8).toList(), afterInserts.map { it.shotIndex })

        // Reorder first and second shots cleanly
        val secondId = afterInserts[1].id
        assertTrue(repo.reorderShot(epId, secondId, moveUp = true))
        val afterReorder = db.dramaDao().getEpisodeShots(epId).sortedBy { it.shotIndex }
        assertEquals(secondId, afterReorder.first().id)
        assertEquals((1..8).toList(), afterReorder.map { it.shotIndex })
    }

    @Test
    fun `deleteEpisode and deleteProject prune synthesisLocks and theaterEpisodeLocks entries`() = runTest {
        val repo = buildRepository("lock_prune")
        val project = repo.createProject(
            title = "锁清理测试",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "验证锁表释放",
            visualStyle = "都市光影",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val epId = "ep_lock_prune"
        db.dramaDao().upsertEpisode(
            Episode(
                id = epId,
                projectId = project.id,
                episodeNumber = 1,
                title = "第1集",
                synopsis = "锁清理剧情"
            ).toEntity()
        )
        val theaterDramaId = "user_drama_${project.id}"
        val theaterEpId = "te_user_$epId"
        val videoFile = File(testRootDir, "theater_video.mp4").apply { writeBytes(ByteArray(2048)) }

        db.dramaDao().upsertTheaterDrama(
            TheaterDramaItem(
                id = theaterDramaId,
                title = project.title,
                subtitle = project.logline,
                genre = project.genre,
                totalEpisodes = 1,
                updatedEpisodes = 1,
                rating = 9.5f,
                hotScoreLabel = "100万热度",
                modelBadge = "本地演练",
                isUserCreated = true,
                sourceProjectId = project.id,
                coverPaletteStart = 0xFFFFB800L,
                coverPaletteEnd = 0xFFEA580CL
            ).toEntity()
        )
        val theaterEp = TheaterEpisodeItem(
            id = theaterEpId,
            dramaId = theaterDramaId,
            episodeNumber = 1,
            title = "第1集",
            synopsis = "剧场第1集",
            videoUri = videoFile.absolutePath
        )
        db.dramaDao().upsertTheaterEpisode(theaterEp.toEntity())

        // Populate theaterEpisodeLocks and synthesisLocks
        repo.toggleLikeEpisode(theaterEp)
        @Suppress("UNCHECKED_CAST")
        val theaterLocksField = DramaRepository::class.java.getDeclaredField("theaterEpisodeLocks").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        val theaterLocks = theaterLocksField.get(repo) as ConcurrentHashMap<String, *>
        assertTrue(theaterLocks.containsKey(theaterEpId))

        @Suppress("UNCHECKED_CAST")
        val synthLocksField = DramaRepository::class.java.getDeclaredField("synthesisLocks").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        val synthLocks = synthLocksField.get(repo) as ConcurrentHashMap<String, Any>
        synthLocks[videoFile.absolutePath] = Mutex()
        assertTrue(synthLocks.containsKey(videoFile.absolutePath))

        repo.deleteEpisode(epId)
        assertFalse(theaterLocks.containsKey(theaterEpId))
        assertFalse(synthLocks.containsKey(videoFile.absolutePath))

        // Re-populate and verify deleteProject also prunes locks
        val ep2Id = "ep_lock_prune_2"
        val theaterEp2Id = "te_user_$ep2Id"
        val videoFile2 = File(testRootDir, "theater_video_2.mp4").apply { writeBytes(ByteArray(2048)) }
        db.dramaDao().upsertEpisode(
            Episode(
                id = ep2Id,
                projectId = project.id,
                episodeNumber = 2,
                title = "第2集",
                synopsis = "锁清理第2集"
            ).toEntity()
        )
        val theaterEp2 = TheaterEpisodeItem(
            id = theaterEp2Id,
            dramaId = theaterDramaId,
            episodeNumber = 2,
            title = "第2集",
            synopsis = "剧场第2集",
            videoUri = videoFile2.absolutePath
        )
        db.dramaDao().upsertTheaterEpisode(theaterEp2.toEntity())
        repo.toggleLikeEpisode(theaterEp2)
        synthLocks[videoFile2.absolutePath] = Mutex()

        repo.deleteProject(project.id)
        assertFalse(theaterLocks.containsKey(theaterEp2Id))
        assertFalse(synthLocks.containsKey(videoFile2.absolutePath))
        assertNotNull(repo.getLockedShotIds())
    }
}
