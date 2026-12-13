package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.LocalDemoVideoAdapter
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import com.huangguo.drama.media.VideoQualityInspector
import com.huangguo.drama.media.QaVerdict
import com.huangguo.drama.testutil.mp4HeaderFixture
import kotlinx.coroutines.test.runTest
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

@RunWith(RobolectricTestRunner::class)
class PrePublishQaAndContinuationTest {

    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = File(context.cacheDir, "qa_cont_test_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        db.close()
        testRootDir.deleteRecursively()
    }

    private fun buildRepository(): DramaRepository {
        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val theaterCacheDir = File(testRootDir, "theater_cache").apply { mkdirs() }
        val exportsDir = File(testRootDir, "exports").apply { mkdirs() }
        val keyframesDir = File(testRootDir, "keyframes").apply { mkdirs() }
        val okHttpClient = OkHttpClient()
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val configStore = SecureConfigStore(context)
        val synthesizer = LocalDramaVideoSynthesizer()
        val registry = VideoModelAdapterRegistry(
            listOf(LocalDemoVideoAdapter(synthesizer, shotsDir))
        )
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
            keyframesDir = keyframesDir
        )
    }

    @Test
    fun inspectExportedEpisode_handlesMissingEmptyAndValidMp4Files() {
        val missingFile = File(testRootDir, "missing_episode.mp4")
        val missingReport = VideoQualityInspector.inspectExportedEpisode(missingFile)
        assertFalse(missingReport.passed)
        assertEquals(0L, missingReport.fileSizeBytes)
        assertTrue(missingReport.issues.isNotEmpty())
        assertTrue(missingReport.summary.contains("不存在"))

        val emptyFile = File(testRootDir, "empty_episode.mp4").apply { writeBytes(ByteArray(0)) }
        val emptyReport = VideoQualityInspector.inspectExportedEpisode(emptyFile)
        assertFalse(emptyReport.passed)
        assertEquals(0L, emptyReport.fileSizeBytes)
        assertTrue(emptyReport.issues.isNotEmpty())
        assertTrue(emptyReport.summary.contains("空"))

        // 体积足够但内容不是视频容器的文件必须判失败（旧行为会把它当成“基础校验通过”）
        val nonVideoFile = File(testRootDir, "non_video_episode.mp4").apply {
            writeBytes(ByteArray(64) { idx -> (idx + 1).toByte() })
        }
        val nonVideoReport = VideoQualityInspector.inspectExportedEpisode(nonVideoFile)
        assertFalse("非视频容器成片不得通过质检", nonVideoReport.passed)
        assertEquals(QaVerdict.FAILED, nonVideoReport.verdict)
        assertEquals(64L, nonVideoReport.fileSizeBytes)
        assertTrue(nonVideoReport.summary.contains("容器"))

        // 合法 ftyp 头但当前环境无法解码：属于“未验证”，不得标记为已验证通过
        val headerFile = File(testRootDir, "header_episode.mp4").apply {
            writeBytes(
                byteArrayOf(
                    0x00, 0x00, 0x00, 0x18,
                    0x66, 0x74, 0x79, 0x70,
                    0x69, 0x73, 0x6F, 0x6D,
                    0x00, 0x00, 0x02, 0x00,
                    0x69, 0x73, 0x6F, 0x6D,
                    0x6D, 0x70, 0x34, 0x31
                )
            )
        }
        val headerReport = VideoQualityInspector.inspectExportedEpisode(headerFile)
        assertFalse(headerReport.passed)
        assertEquals(QaVerdict.UNKNOWN, headerReport.verdict)
        assertFalse("UNKNOWN 不得被当作已验证通过", headerReport.verified)
        assertTrue(headerReport.summary.isNotBlank())
    }

    @Test
    fun generateNextEpisode_persistsOfflineContinuationAndInspectsExport() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "天穹继承人",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "隐忍三年一朝亮牌",
            visualStyle = "暖金冷青对比",
            providerId = "local_demo"
        )
        val lead = CharacterAsset(
            id = "char_lead_1",
            projectId = project.id,
            name = "顾北辰",
            roleTag = "男主",
            appearancePrompt = "剑眉星目，黑风衣",
            wardrobePrompt = "黑色风衣",
            accentColor = 0xFFFFB800L
        )
        val scene = SceneAsset(
            id = "scene_hall_1",
            projectId = project.id,
            name = "天穹宴会厅",
            environmentPrompt = "水晶吊灯与大理石地面",
            lightingStyle = "高对比暖金"
        )
        repo.saveCharacter(lead)
        repo.saveScene(scene)

        val ep1 = Episode(
            id = "ep_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集：暴雨亮牌",
            synopsis = "主角在宴会厅揭开第一层身份",
            hookEnding = "黑金请柬突然亮起"
        )
        db.dramaDao().upsertEpisode(ep1.toEntity())
        val ep1LastShot = StoryboardShot(
            id = "shot_ep1_last",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 2,
            characterIds = listOf(lead.id),
            sceneId = scene.id,
            visualPrompt = "顾北辰举起黑金令牌，众人跪地惊呼",
            dialogue = "「这才刚刚开始。」"
        )
        repo.saveShot(ep1LastShot)

        val nextRes = repo.generateNextEpisode(project.id)
        assertTrue(nextRes.isSuccess)
        val nextEp = nextRes.getOrThrow()
        assertEquals(2, nextEp.episodeNumber)
        assertEquals(project.id, nextEp.projectId)

        val persistedEpisodes = db.dramaDao().getProjectEpisodes(project.id)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        assertEquals(2, persistedEpisodes.size)
        assertEquals(nextEp.id, persistedEpisodes.last().id)

        val persistedShots = db.dramaDao().getEpisodeShots(nextEp.id)
        assertTrue(persistedShots.isNotEmpty())

        // Verify inspectExportedEpisode fails before export and succeeds after export path is set
        val beforeExportQa = repo.inspectExportedEpisode(ep1.id)
        assertTrue(beforeExportQa.isFailure)

        val exportedMp4 = File(testRootDir, "ep1_exported.mp4").apply {
            writeBytes(mp4HeaderFixture())
        }
        db.dramaDao().upsertEpisode(ep1.copy(exportedVideoPath = exportedMp4.absolutePath).toEntity())
        val afterExportQa = repo.inspectExportedEpisode(ep1.id)
        assertTrue(afterExportQa.isSuccess)
        assertEquals(QaVerdict.UNKNOWN, afterExportQa.getOrThrow().verdict)
    }
}
