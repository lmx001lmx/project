package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.AutoEpisodeDirector
import com.huangguo.drama.data.remote.CloudTtsService
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.ParsedNovelBook
import com.huangguo.drama.domain.ParsedNovelChapter
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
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
class BackupV5AndAutoNovelDirectorTest {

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
        testRootDir = File(context.cacheDir, "backup_v5_auto_novel_${UUID.randomUUID().toString().take(8)}").apply {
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
        exportsDir: File = File(testRootDir, "exports").apply { mkdirs() }
    ): DramaRepository {
        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val theaterCacheDir = File(testRootDir, "theater_cache").apply { mkdirs() }
        val keyframesDir = File(testRootDir, "keyframes").apply { mkdirs() }
        val audioDir = File(testRootDir, "audio").apply { mkdirs() }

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
                    writeBytes(ByteArray(128) { idx -> (idx + 1).toByte() })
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
            audioDir = audioDir
        )
    }

    @Test
    fun `ProjectBackupManager exportProjectToFile and importProjectFromFile preserve all Room v5 novel fields`() = runTest {
        val project = DramaProject(
            id = "proj_v5_origin",
            title = "江城旧卷录",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "民国旧港一桩跨越十年的卷宗谜案",
            visualStyle = "35mm真人写实电影质感，2.39:1宽银幕",
            aspectRatio = VideoAspectRatio.CINEMA_21_9.ratio,
            defaultProviderId = VideoProviderType.LOCAL_DEMO.id,
            narratorVoiceId = "zh_female_storyteller",
            storyBibleNotes = "【全书设定】故事发生在民国二十六年秋，江城旧码头雾气终年不散。"
        )
        val character = CharacterAsset(
            id = "char_v5_1",
            projectId = project.id,
            name = "沈砚舟",
            roleTag = "男主",
            appearancePrompt = "清瘦冷峻的东亚青年，眼神沉静",
            wardrobePrompt = "深灰毛呢大衣与旧怀表"
        )
        val scene = SceneAsset(
            id = "scene_v5_1",
            projectId = project.id,
            name = "老宅书房",
            environmentPrompt = "潮湿青砖老宅书房，煤油灯微光映照红木书桌",
            lightingStyle = "冷暖对比自然光"
        )
        val novelText = "深秋的雨一直下到子夜，青石板街在煤油灯下泛着微冷的水光。沈砚舟推开书房木门，将沾满泥点的铜锁木匣放在桌上。"
        val episode = Episode(
            id = "ep_v5_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一章 雨夜归卷",
            synopsis = "沈砚舟冒雨带回三年前失踪的铜锁木匣。",
            hookEnding = "火漆印下藏着半枚熟悉的私章。",
            storyMemorySummary = "第一章结束时木匣已开启，发现顾明轩旧货单。",
            sourceNovelText = novelText
        )
        val shot = StoryboardShot(
            id = "shot_v5_1",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            scale = ShotScale.MS,
            characterIds = listOf(character.id),
            sceneId = scene.id,
            visualPrompt = "煤油灯微光下，沈砚舟缓缓拂去木匣上的雨水与泥痕",
            dialogue = "「三年前那批卷宗，终于回到桌面上了。」",
            narration = "窗外惊雷滚过，烛火微微一晃，旧案的帷幕就此拉开。",
            durationSeconds = 6,
            status = ShotStatus.DRAFT
        )
        val take = ShotTake(
            id = "take_v5_1",
            shotId = shot.id,
            projectId = project.id,
            providerId = VideoProviderType.LOCAL_DEMO.id,
            localVideoPath = "/tmp/take_v5_1.mp4",
            isSelected = true
        )

        val backupFile = File(testRootDir, "v5_full_backup.json")
        val summary = ProjectBackupManager.exportProjectToFile(
            project = project,
            characters = listOf(character),
            scenes = listOf(scene),
            episodes = listOf(episode),
            shots = listOf(shot),
            takes = listOf(take),
            outputFile = backupFile
        )

        assertTrue(backupFile.exists())
        assertEquals(backupFile.absolutePath, summary.filePath)
        val rawJson = backupFile.readText(Charsets.UTF_8)
        assertTrue(rawJson.contains("\"narratorVoiceId\""))
        assertTrue(rawJson.contains("\"storyBibleNotes\""))
        assertTrue(rawJson.contains("\"sourceNovelText\""))
        assertTrue(rawJson.contains("\"narration\""))
        assertTrue(rawJson.contains("\"aspectRatio\": \"21:9\""))

        val remapped = ProjectBackupManager.importProjectFromFile(backupFile)
        assertNotEquals(project.id, remapped.project.id)
        assertEquals(VideoAspectRatio.CINEMA_21_9.ratio, remapped.project.aspectRatio)
        assertEquals("zh_female_storyteller", remapped.project.narratorVoiceId)
        assertEquals(project.storyBibleNotes, remapped.project.storyBibleNotes)
        assertEquals(1, remapped.episodes.size)
        assertEquals(novelText, remapped.episodes.first().sourceNovelText)
        assertEquals(1, remapped.shots.size)
        assertEquals(shot.narration, remapped.shots.first().narration)
        assertEquals(remapped.episodes.first().id, remapped.shots.first().episodeId)
        assertEquals(remapped.scenes.first().id, remapped.shots.first().sceneId)
        assertEquals(listOf(remapped.characters.first().id), remapped.shots.first().characterIds)

        // Verify repository round-trip through Room database
        val repo = buildRepository()
        val importedProject = repo.importProjectBackupJson(backupFile).getOrThrow()
        val persistedProject = db.dramaDao().getProject(importedProject.id)?.toDomain()
        assertNotNull(persistedProject)
        assertEquals("zh_female_storyteller", persistedProject?.narratorVoiceId)
        assertEquals(project.storyBibleNotes, persistedProject?.storyBibleNotes)
        assertEquals(VideoAspectRatio.CINEMA_21_9.ratio, persistedProject?.aspectRatio)

        val persistedEpisodes = db.dramaDao().getProjectEpisodes(importedProject.id).map { it.toDomain() }
        assertEquals(novelText, persistedEpisodes.first().sourceNovelText)
        val persistedShots = db.dramaDao().getProjectShots(importedProject.id).map { it.toDomain() }
        assertEquals(shot.narration, persistedShots.first().narration)
    }

    @Test
    fun `ProjectBackupManager importProjectFromFile is backward compatible with legacy JSON missing v5 fields`() {
        val legacyJson = """
            {
              "schemaVersion": 1,
              "exportedAt": 1700000000000,
              "project": {
                "id": "proj_legacy_1",
                "title": "旧版工程备份",
                "genre": "ANCIENT_MYSTERY",
                "logline": "不含v5字段的旧版备份"
              },
              "characters": [],
              "scenes": [],
              "episodes": [
                {
                  "id": "ep_legacy_1",
                  "projectId": "proj_legacy_1",
                  "episodeNumber": 1,
                  "title": "第1集",
                  "synopsis": "旧版剧集梗概"
                }
              ],
              "shots": [
                {
                  "id": "shot_legacy_1",
                  "episodeId": "ep_legacy_1",
                  "projectId": "proj_legacy_1",
                  "shotIndex": 1,
                  "visualPrompt": "旧版分镜画面",
                  "dialogue": "旧版台词"
                }
              ],
              "takes": []
            }
        """.trimIndent()

        val legacyFile = File(testRootDir, "legacy_v1_backup.json").apply {
            writeText(legacyJson, Charsets.UTF_8)
        }

        val remapped = ProjectBackupManager.importProjectFromFile(legacyFile)
        assertEquals("旧版工程备份", remapped.project.title)
        assertEquals(VideoAspectRatio.LANDSCAPE_16_9.ratio, remapped.project.aspectRatio)
        assertEquals("", remapped.project.storyBibleNotes)
        assertTrue(remapped.project.narratorVoiceId.isNotBlank())
        assertEquals(1, remapped.episodes.size)
        assertEquals("", remapped.episodes.first().sourceNovelText)
        assertEquals(1, remapped.shots.size)
        assertEquals("", remapped.shots.first().narration)
    }

    @Test
    fun `AutoEpisodeDirector auto-adapts empty novel chapter and generates audio for narration-only shots`() = runTest {
        val workDir = File(testRootDir, "director_novel_loop").apply { mkdirs() }
        fun makeValidFile(name: String): File = File(workDir, name).apply {
            writeBytes(ByteArray(64) { 3 })
        }

        val stateById = linkedMapOf<String, StoryboardShot>()
        val adaptedEpisodeIds = mutableListOf<String>()
        val audioCalledShotIds = mutableListOf<String>()
        val progressStages = mutableListOf<String>()

        val director = AutoEpisodeDirector()
        val summary = director.produceEpisodeEndToEnd(
            episodeId = "ep_novel_zero_shots",
            loadShots = { stateById.values.toList() },
            generateAudio = { shotId ->
                audioCalledShotIds.add(shotId)
                val audioFile = makeValidFile("$shotId.wav")
                val updated = stateById.getValue(shotId).copy(
                    localAudioPath = audioFile.absolutePath,
                    audioDurationMs = 4500L
                )
                stateById[shotId] = updated
                Result.success(updated)
            },
            generateKeyframe = { shotId ->
                val kfFile = makeValidFile("$shotId.jpg")
                val updated = stateById.getValue(shotId).copy(keyframeLocalPath = kfFile.absolutePath)
                stateById[shotId] = updated
                Result.success(updated)
            },
            extractPrevTailFrame = { shotId ->
                val tailFile = makeValidFile("${shotId}_tail.jpg")
                val updated = stateById.getValue(shotId).copy(keyframeLocalPath = tailFile.absolutePath)
                stateById[shotId] = updated
                Result.success(updated)
            },
            generateVideo = { shotId, _ ->
                val videoFile = makeValidFile("$shotId.mp4")
                val updated = stateById.getValue(shotId).copy(
                    localVideoPath = videoFile.absolutePath,
                    status = ShotStatus.COMPLETED
                )
                stateById[shotId] = updated
                Result.success(updated)
            },
            assembleEpisode = { epId, _, _, _ ->
                val outFile = makeValidFile("${epId}_final.mp4")
                Result.success(outFile.absolutePath)
            },
            onProgress = { progress -> progressStages.add(progress.stage) },
            adaptChapterFaithfully = { epId ->
                adaptedEpisodeIds.add(epId)
                val narrationOnlyShot = StoryboardShot(
                    id = "shot_narration_only",
                    episodeId = epId,
                    projectId = "proj_novel",
                    shotIndex = 1,
                    scale = ShotScale.WS,
                    visualPrompt = "暴雨夜青石板长街全景，煤油灯光在积水中拉长",
                    dialogue = "",
                    narration = "深秋的雨一直下到子夜，整座雾港陷入死寂。",
                    durationSeconds = 5
                )
                val dialogueShot = StoryboardShot(
                    id = "shot_dialogue_2",
                    episodeId = epId,
                    projectId = "proj_novel",
                    shotIndex = 2,
                    scale = ShotScale.CU,
                    visualPrompt = "沈砚舟推开木门的特写，眉眼沉静",
                    dialogue = "「卷宗已经带回来了。」",
                    narration = "",
                    durationSeconds = 5
                )
                stateById[narrationOnlyShot.id] = narrationOnlyShot
                stateById[dialogueShot.id] = dialogueShot
                Result.success(listOf(narrationOnlyShot, dialogueShot))
            },
            episodeSourceNovelText = "深秋的雨一直下到子夜，整座雾港陷入死寂。沈砚舟推开木门说道：「卷宗已经带回来了。」"
        )

        assertEquals(listOf("ep_novel_zero_shots"), adaptedEpisodeIds)
        assertEquals(listOf("shot_narration_only", "shot_dialogue_2"), audioCalledShotIds)
        assertEquals(2, summary.totalShots)
        assertEquals(2, summary.audioGenerated)
        assertEquals(2, summary.videosSucceeded)
        assertEquals(0, summary.videosFailed)
        assertFalse(summary.exportedVideoPath.isNullOrBlank())
        assertTrue(progressStages.any { it.contains("忠实拆解") })
    }

    @Test
    fun `DramaRepository batchAdaptChaptersFaithfully adapts chapters sequentially and updates storyMemorySummary`() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "雾港长歌",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "旧港三夜连环谜案",
            visualStyle = "16:9电影级真人写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )

        val chapter1Text = """
            深秋的雨一直下到子夜，青石板街在煤油灯的微光下泛着冷意。
            沈砚舟撑着黑伞走进老宅书房，将一只沾满泥点的铜锁木匣轻轻放在红木书桌上。
            林清音从窗边转过身，低声问道：「你真的从江边码头把三年前的卷宗找回来了？」
            沈砚舟沉声说道：「里面还有顾明轩当年亲手签下的货单。」
        """.trimIndent()
        val chapter2Text = """
            次日清晨，雾气笼罩江城码头，汽笛在江面上远远回荡。
            沈砚舟带着誊抄好的账册走进海关旧库，货箱缝隙里露出半截焦黑的封条。
            顾明轩站在二楼回廊阴影里冷笑道：「沈先生查了三年，还是只看到我想让你看的那一页。」
            林清音迅速举起相机，快门声在空旷的仓库里格外清脆。
        """.trimIndent()

        val book = ParsedNovelBook(
            bookTitle = "雾港长歌",
            totalWordCount = chapter1Text.length + chapter2Text.length,
            chapters = listOf(
                ParsedNovelChapter(1, "第一章 雨夜归卷", chapter1Text, chapter1Text.length),
                ParsedNovelChapter(2, "第二章 码头对峙", chapter2Text, chapter2Text.length)
            )
        )
        val importedEpisodes = repo.importNovelBook(project.id, book).getOrThrow()
        assertEquals(2, importedEpisodes.size)

        val progressLog = mutableListOf<Triple<Int, Int, String>>()
        val batchResult = repo.batchAdaptChaptersFaithfully(
            projectId = project.id,
            episodeIds = emptyList(),
            targetShotCount = 6,
            onProgress = { current, total, msg ->
                progressLog.add(Triple(current, total, msg))
            }
        )

        assertTrue("Expected success but got ${batchResult.exceptionOrNull()}", batchResult.isSuccess)
        assertEquals(2, batchResult.getOrThrow())
        assertEquals(2, progressLog.size)
        assertEquals(1, progressLog[0].first)
        assertEquals(2, progressLog[0].second)
        assertEquals(2, progressLog[1].first)
        assertEquals(2, progressLog[1].second)

        val dao = db.dramaDao()
        importedEpisodes.forEach { ep ->
            val shots = dao.getEpisodeShots(ep.id).map { it.toDomain() }
            assertTrue("Episode ${ep.episodeNumber} should have adapted shots", shots.size >= 4)
            val updatedEp = dao.getEpisode(ep.id)?.toDomain()
            assertTrue(
                "Episode ${ep.episodeNumber} should have storyMemorySummary",
                !updatedEp?.storyMemorySummary.isNullOrBlank()
            )
        }
    }

    @Test
    fun `DramaRepository buildLongFilmChapterTimestamps generates 00_00 chapter directory`() = runTest {
        val exportsDir = File(testRootDir, "exports_chapters").apply { mkdirs() }
        val repo = buildRepository(exportsDir = exportsDir)
        val dao = db.dramaDao()

        val project = repo.createProject(
            title = "长河落日",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "边城风云长篇真人剧",
            visualStyle = "16:9电影宽屏写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )

        val ep1Video = File(exportsDir, "ep1_exported.mp4").apply { writeBytes(ByteArray(256) { 1 }) }
        val ep2Video = File(exportsDir, "ep2_exported.mp4").apply { writeBytes(ByteArray(256) { 2 }) }

        val ep1 = Episode(
            id = "ep_ts_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一章 雨夜归卷",
            synopsis = "旧案重提",
            exportedVideoPath = ep1Video.absolutePath
        )
        val ep2 = Episode(
            id = "ep_ts_2",
            projectId = project.id,
            episodeNumber = 2,
            title = "第二章 码头对峙",
            synopsis = "正面交锋",
            exportedVideoPath = ep2Video.absolutePath
        )
        dao.upsertEpisodes(listOf(ep1.toEntity(), ep2.toEntity()))

        dao.upsertShots(
            listOf(
                StoryboardShot(
                    id = "shot_ts_1",
                    episodeId = ep1.id,
                    projectId = project.id,
                    shotIndex = 1,
                    visualPrompt = "雨夜街景",
                    dialogue = "卷宗回来了。",
                    durationSeconds = 5
                ).toEntity(),
                StoryboardShot(
                    id = "shot_ts_2",
                    episodeId = ep1.id,
                    projectId = project.id,
                    shotIndex = 2,
                    visualPrompt = "书房特写",
                    dialogue = "打开看看。",
                    durationSeconds = 5
                ).toEntity(),
                StoryboardShot(
                    id = "shot_ts_3",
                    episodeId = ep2.id,
                    projectId = project.id,
                    shotIndex = 1,
                    visualPrompt = "江城码头全景",
                    dialogue = "你果然来了。",
                    durationSeconds = 6
                ).toEntity()
            )
        )

        val result = repo.buildLongFilmChapterTimestamps(project.id, emptyList())
        assertTrue("Expected success but got ${result.exceptionOrNull()}", result.isSuccess)
        val directoryText = result.getOrThrow()
        assertTrue("Expected 00:00 start timestamp, actual=\n$directoryText", directoryText.contains("00:00"))
        assertTrue("Expected chapter 1 title, actual=\n$directoryText", directoryText.contains("第一章 雨夜归卷"))
        assertTrue("Expected chapter 2 title, actual=\n$directoryText", directoryText.contains("第二章 码头对峙"))

        val chaptersFile = File(exportsDir, "longfilm_${project.id}_chapters.txt")
        assertTrue(chaptersFile.exists())
        assertEquals(directoryText, chaptersFile.readText(Charsets.UTF_8))
    }
}
