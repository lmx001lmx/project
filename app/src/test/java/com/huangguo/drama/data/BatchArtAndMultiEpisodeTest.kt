package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.AutoProductionProgress
import com.huangguo.drama.data.remote.CloudTtsService
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BatchArtAndMultiEpisodeTest {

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
        testRootDir = File(context.cacheDir, "batch_art_multi_ep_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        db.close()
        testRootDir.deleteRecursively()
    }

    private fun buildRepository(
        includeCloudTts: Boolean = true,
        fakeVideoAdapter: VideoModelAdapter? = null
    ): DramaRepository {
        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val theaterCacheDir = File(testRootDir, "theater_cache").apply { mkdirs() }
        val exportsDir = File(testRootDir, "exports").apply { mkdirs() }
        val keyframesDir = File(testRootDir, "keyframes").apply { mkdirs() }
        val audioDir = File(testRootDir, "audio").apply { mkdirs() }

        val okHttpClient = OkHttpClient()
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val configStore = SecureConfigStore(context)
        val synthesizer = LocalDramaVideoSynthesizer()

        val activeAdapter = fakeVideoAdapter ?: object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.LOCAL_DEMO

            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission {
                val outFile = File(shotsDir, "fake_${request.shotId}.mp4").apply {
                    writeBytes(com.huangguo.drama.testutil.mp4HeaderFixture(128))
                }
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

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "OK", 1L)
        }

        val registry = VideoModelAdapterRegistry(listOf(activeAdapter))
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
            cloudTtsService = if (includeCloudTts) CloudTtsService(okHttpClient, audioDir, context) else null,
            keyframesDir = keyframesDir,
            audioDir = audioDir
        )
    }

    @Test
    fun `generateAllProjectCharacterPortraitsAndScenes generates missing assets and skips existing ones`() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "风起云涌",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "全员定妆与场景概念批量生成测试",
            visualStyle = "电影级暖金冷青对比",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )

        val charMissing1 = CharacterAsset(
            id = "char_m1",
            projectId = project.id,
            name = "沈墨",
            roleTag = "男主",
            appearancePrompt = "剑眉星目，黑色西装",
            wardrobePrompt = "定制黑西装"
        )
        val charMissing2 = CharacterAsset(
            id = "char_m2",
            projectId = project.id,
            name = "苏晚晴",
            roleTag = "女主",
            appearancePrompt = "清冷干练，酒红长裙",
            wardrobePrompt = "酒红礼服"
        )
        val charExisting = CharacterAsset(
            id = "char_existing",
            projectId = project.id,
            name = "林老太爷",
            roleTag = "配角",
            appearancePrompt = "白发威严",
            wardrobePrompt = "唐装",
            referenceImageUrl = "https://example.com/existing_char.png"
        )
        repo.saveCharacter(charMissing1)
        repo.saveCharacter(charMissing2)
        repo.saveCharacter(charExisting)

        val sceneMissing1 = SceneAsset(
            id = "scene_m1",
            projectId = project.id,
            name = "天穹集团大厅",
            environmentPrompt = "挑高大理石与水晶吊灯"
        )
        val sceneMissing2 = SceneAsset(
            id = "scene_m2",
            projectId = project.id,
            name = "暴雨天台",
            environmentPrompt = "霓虹雨夜与高楼天际线"
        )
        val sceneExisting = SceneAsset(
            id = "scene_existing",
            projectId = project.id,
            name = "老宅书房",
            environmentPrompt = "红木书架与台灯",
            localImagePath = "/tmp/existing_scene.png"
        )
        repo.saveScene(sceneMissing1)
        repo.saveScene(sceneMissing2)
        repo.saveScene(sceneExisting)

        val progressMessages = mutableListOf<String>()
        val result = repo.generateAllProjectCharacterPortraitsAndScenes(project.id) { msg ->
            progressMessages += msg
        }

        assertTrue(result.isSuccess)
        val (charCount, sceneCount) = result.getOrThrow()
        assertEquals(2, charCount)
        assertEquals(2, sceneCount)
        assertEquals(4, progressMessages.size)

        val persistedChars = db.dramaDao().getCharacters(project.id).map { it.toDomain() }.associateBy { it.id }
        assertTrue(persistedChars.getValue("char_m1").referenceImageUrl.isNotBlank())
        assertTrue(persistedChars.getValue("char_m2").referenceImageUrl.isNotBlank())
        assertEquals("https://example.com/existing_char.png", persistedChars.getValue("char_existing").referenceImageUrl)

        val persistedScenes = db.dramaDao().getScenes(project.id).map { it.toDomain() }.associateBy { it.id }
        assertTrue(persistedScenes.getValue("scene_m1").localImagePath.isNotBlank())
        assertTrue(persistedScenes.getValue("scene_m2").localImagePath.isNotBlank())
        assertEquals("/tmp/existing_scene.png", persistedScenes.getValue("scene_existing").localImagePath)
    }

    @Test
    fun `autoProduceAllEpisodes produces multiple episodes sequentially and returns aggregated report`() = runTest {
        val repo = buildRepository(includeCloudTts = true)
        val project = repo.createProject(
            title = "双集连产测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "连续制片与成片合成测试",
            visualStyle = "高对比写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )

        val ep1 = Episode(
            id = "ep_batch_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集：初露锋芒",
            synopsis = "主角登场"
        )
        val ep2 = Episode(
            id = "ep_batch_2",
            projectId = project.id,
            episodeNumber = 2,
            title = "第2集：反击开始",
            synopsis = "全面反击"
        )
        db.dramaDao().upsertEpisodes(listOf(ep2.toEntity(), ep1.toEntity()))

        val shot1 = StoryboardShot(
            id = "shot_batch_1",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "男主推门而入，逆光特写",
            dialogue = "「我回来了。」",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val shot2 = StoryboardShot(
            id = "shot_batch_2",
            episodeId = ep2.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "男主甩出合同，众人震惊",
            dialogue = "「游戏结束了。」",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        repo.saveShot(shot1)
        repo.saveShot(shot2)

        val progressEvents = mutableListOf<AutoProductionProgress>()
        val result = repo.autoProduceAllEpisodes(
            projectId = project.id,
            burnSubtitles = true,
            enableAutoLipSync = false
        ) { progress ->
            progressEvents += progress
        }

        assertTrue(result.isSuccess)
        val report = result.getOrThrow()
        assertEquals(2, report.totalEpisodes)
        assertEquals(2, report.succeededEpisodes)
        assertEquals(0, report.failedEpisodes)
        assertEquals(2, report.totalShotsSucceeded)
        assertEquals(0, report.totalVideosFailed)
        assertEquals(listOf(ep1.id, ep2.id), report.episodeResults.map { it.episodeId })

        report.episodeResults.forEach { item ->
            assertTrue(item.success)
            val exportedPath = item.summary?.exportedVideoPath.orEmpty()
            assertTrue(exportedPath.isNotBlank())
            assertTrue(File(exportedPath).let { it.exists() && it.length() > 0L })
        }

        assertTrue(progressEvents.any { it.stage.contains("第1集") })
        assertTrue(progressEvents.any { it.stage.contains("第2集") })
    }

    @Test
    fun `auditionCharacterVoice synthesizes non-empty wav file and fails clearly for missing character`() = runTest {
        val repoWithTts = buildRepository(includeCloudTts = true)
        val project = repoWithTts.createProject(
            title = "声纹试听测试",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "角色声纹试听",
            visualStyle = "暖金",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val character = CharacterAsset(
            id = "char_voice_1",
            projectId = project.id,
            name = "顾北辰",
            roleTag = "男主",
            appearancePrompt = "俊朗冷峻",
            wardrobePrompt = "风衣",
            voiceId = "zh_male_calm"
        )
        repoWithTts.saveCharacter(character)

        val auditionWithTts = repoWithTts.auditionCharacterVoice(character.id)
        assertTrue(auditionWithTts.isSuccess)
        val wavFile1 = auditionWithTts.getOrThrow()
        assertTrue(wavFile1.exists())
        assertTrue(wavFile1.length() > 44L)
        val header1 = wavFile1.readBytes().take(12).toByteArray()
        assertEquals("RIFF", String(header1, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(header1, 8, 4, Charsets.US_ASCII))

        val repoFallbackOnly = buildRepository(includeCloudTts = false)
        val auditionFallback = repoFallbackOnly.auditionCharacterVoice(
            characterId = character.id,
            sampleLine = "这一局，我来定规则。"
        )
        assertTrue(auditionFallback.isSuccess)
        val wavFile2 = auditionFallback.getOrThrow()
        assertTrue(wavFile2.exists())
        assertTrue(wavFile2.length() > 44L)

        val missingResult = repoWithTts.auditionCharacterVoice("non_existent_char")
        assertTrue(missingResult.isFailure)
        assertTrue(missingResult.exceptionOrNull()?.message.orEmpty().contains("未找到角色"))
    }
}
