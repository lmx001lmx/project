package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.RemoteTaskPhase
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
class EpisodeBgmCleanupTest {

    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File
    private lateinit var exportsDir: File
    private lateinit var episodeBgmDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = File(context.cacheDir, "bgm_cleanup_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        exportsDir = File(testRootDir, "exports").apply { mkdirs() }
        episodeBgmDir = File(testRootDir, "episode_bgm").apply { mkdirs() }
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
    fun `deleteEpisode removes owned bgm sidecar and audio but keeps other episodes`() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "BGM 清理测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "清理章节级 BGM 资产",
            visualStyle = "写实竖屏",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val targetEpisode = Episode(
            id = "ep_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集",
            synopsis = "开篇"
        )
        val siblingEpisode = Episode(
            id = "ep_1_2",
            projectId = project.id,
            episodeNumber = 2,
            title = "第2集",
            synopsis = "反击"
        )
        db.dramaDao().upsertEpisode(targetEpisode.toEntity())
        db.dramaDao().upsertEpisode(siblingEpisode.toEntity())

        val importedBgm = File(episodeBgmDir, "bgm_ep_1_1700000000.mp3").apply { writeText("audio") }
        val builtInBgm = File(exportsDir, "bgm_ep_1_tense.wav").apply { writeText("audio") }
        val siblingBgm = File(episodeBgmDir, "bgm_ep_1_2_1700000001.mp3").apply { writeText("audio") }
        val foreignBgm = File(episodeBgmDir, "bgm_ep_9_1700000002.mp3").apply { writeText("audio") }
        val sidecar = File(episodeBgmDir, "ep_1.path").apply { writeText(importedBgm.absolutePath) }
        val siblingSidecar = File(episodeBgmDir, "ep_1_2.path").apply { writeText(siblingBgm.absolutePath) }

        repo.deleteEpisode(targetEpisode.id)

        assertFalse("章节 sidecar 应被删除", sidecar.exists())
        assertFalse("本地导入 BGM 应被删除", importedBgm.exists())
        assertFalse("内置情绪 BGM 应被删除", builtInBgm.exists())
        assertTrue("相邻章节 BGM 不得误删", siblingBgm.exists())
        assertTrue("相邻章节 sidecar 不得误删", siblingSidecar.exists())
        assertTrue("其他章节 BGM 不得误删", foreignBgm.exists())
    }

    @Test
    fun `deleteProject cascades bgm cleanup for all episodes`() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "BGM 项目清理测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "删除项目时级联清理 BGM",
            visualStyle = "写实竖屏",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val episode = Episode(
            id = "ep_p1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集",
            synopsis = "开篇"
        )
        db.dramaDao().upsertEpisode(episode.toEntity())

        val importedBgm = File(episodeBgmDir, "bgm_ep_p1_1700000000.mp3").apply { writeText("audio") }
        val sidecar = File(episodeBgmDir, "ep_p1.path").apply { writeText(importedBgm.absolutePath) }
        val unrelatedBgm = File(episodeBgmDir, "bgm_ep_other_1700000003.mp3").apply { writeText("audio") }

        repo.deleteProject(project.id)

        assertFalse(sidecar.exists())
        assertFalse(importedBgm.exists())
        assertTrue(unrelatedBgm.exists())
    }
}
