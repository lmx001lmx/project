package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.local.ProjectShotProgressRow
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.CloudTtsService
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.DramaGenre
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.PI
import kotlin.math.sin

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AudioFirstAndArchiveV2IntegrationTest {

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
        testRootDir = File(context.cacheDir, "audio_first_archive_v2_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        db.close()
        testRootDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun buildRepository(): DramaRepository {
        val exportsDir = File(testRootDir, "exports").apply { mkdirs() }
        val keyframesDir = File(testRootDir, "keyframes").apply { mkdirs() }
        val audioDir = File(testRootDir, "audio").apply { mkdirs() }
        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val theaterCacheDir = File(testRootDir, "theater_cache").apply { mkdirs() }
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

    @Test
    fun exportAndImportPortableProjectArchive_roundTripsFullV2Sidecars() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()

        val project = repo.createProject(
            title = "归档测试短剧",
            genre = DramaGenre.AI_COMIC,
            logline = "验证 v2 工程包全量 Sidecar 往返还原",
            visualStyle = "赛博国风",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )

        val ep1 = Episode(
            id = "ep_v2_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一章 雨夜惊变",
            synopsis = "主角登场",
            hookEnding = "黑影逼近"
        )
        val ep2 = Episode(
            id = "ep_v2_2",
            projectId = project.id,
            episodeNumber = 2,
            title = "第二章 绝地反击",
            synopsis = "反转高潮",
            hookEnding = "未完待续"
        )
        dao.upsertEpisodes(listOf(ep1.toEntity(), ep2.toEntity()))

        val shot1 = makeDomainShot("shot_v2_1", project.id, ep1.id, 1, ShotStatus.COMPLETED, "")
        val shot2 = makeDomainShot("shot_v2_2", project.id, ep2.id, 1, ShotStatus.DRAFT, "")
        dao.upsertShots(listOf(shot1.toEntity(), shot2.toEntity()))

        // 1. Glossary + intro/outro videos
        val introBytes = "INTRO_MP4_PAYLOAD_001".toByteArray(Charsets.UTF_8)
        val outroBytes = "OUTRO_MP4_PAYLOAD_002".toByteArray(Charsets.UTF_8)
        val introFile = File(testRootDir, "intro_src.mp4").apply { writeBytes(introBytes) }
        val outroFile = File(testRootDir, "outro_src.mp4").apply { writeBytes(outroBytes) }
        repo.saveProjectGlossary(
            project.id,
            ProjectGlossaryConfig(
                pronunciationMap = mapOf("沈渊" to "审渊", "玄冥宗" to "悬明宗"),
                customNegativePrompt = "lowres, watermark, extra fingers",
                introVideoPath = introFile.absolutePath,
                outroVideoPath = outroFile.absolutePath
            )
        )

        // 2. Locked shots (including one unrelated shot to verify project filtering)
        repo.toggleShotLocked(shot1.id)
        repo.toggleShotLocked("unrelated_shot_999")

        // 3. Episode BGM
        val bgmBytes = "BGM_WAV_PAYLOAD_EP1_987654321".toByteArray(Charsets.UTF_8)
        val srcBgmFile = File(testRootDir, "ep1_custom_bgm.wav").apply { writeBytes(bgmBytes) }
        repo.updateEpisodeBgmPath(ep1.id, srcBgmFile.absolutePath)

        // 4. Shot take file
        val takeBytes = "SHOT_TAKE_MP4_BYTES_XYZ".toByteArray(Charsets.UTF_8)
        val shotTakeDir = File(testRootDir, "shot_takes/${shot1.id}").apply { mkdirs() }
        File(shotTakeDir, "take_1700000001000_ab12.mp4").writeBytes(takeBytes)

        // 5. Cost ledger lines (1 for this project, 1 for another project)
        val ledgerFile = File(testRootDir, "actual_cost_ledger.jsonl")
        val ownLedgerLine =
            """{"id":"ledger_1","timestamp":1700000002000,"shotId":"${shot1.id}","providerId":"seedance","providerName":"即梦 Seedance","modelName":"seedance-1.0","action":"submit","durationSeconds":5,"amountCny":3.6}"""
        val otherLedgerLine =
            """{"id":"ledger_2","timestamp":1700000003000,"shotId":"other_shot_1","providerId":"kling","providerName":"可灵 Kling","modelName":"kling-v2","action":"submit","durationSeconds":5,"amountCny":9.9}"""
        ledgerFile.writeText("$ownLedgerLine\n$otherLedgerLine\n", Charsets.UTF_8)

        // 6. Last active episode ID
        repo.saveLastActiveEpisodeId(project.id, ep2.id)

        // Export v2 portable archive
        val archiveZip = File(testRootDir, "exports/portable_v2_test.zip")
        val exportResult = repo.exportPortableProjectArchive(project.id, archiveZip)
        assertTrue("Export failed: ${exportResult.exceptionOrNull()}", exportResult.isSuccess)
        assertTrue(archiveZip.exists() && archiveZip.length() > 0L)

        // Import v2 portable archive
        val importResult = repo.importPortableProjectArchive(archiveZip)
        assertTrue("Import failed: ${importResult.exceptionOrNull()}", importResult.isSuccess)
        val importedProject = importResult.getOrThrow()
        assertNotEquals(project.id, importedProject.id)
        assertEquals(project.title, importedProject.title)

        val importedEpisodes = dao.getProjectEpisodes(importedProject.id).sortedBy { it.episodeNumber }
        assertEquals(2, importedEpisodes.size)
        val importedEp1 = importedEpisodes[0]
        val importedEp2 = importedEpisodes[1]

        val importedEp1Shots = repo.observeEpisodeShots(importedEp1.id).first()
        assertEquals(1, importedEp1Shots.size)
        val importedShot1 = importedEp1Shots.first()

        // Verify 1: Glossary + intro/outro paths
        val restoredGlossary = repo.getProjectGlossary(importedProject.id)
        assertEquals(mapOf("沈渊" to "审渊", "玄冥宗" to "悬明宗"), restoredGlossary.pronunciationMap)
        assertEquals("lowres, watermark, extra fingers", restoredGlossary.customNegativePrompt)
        val restoredIntro = File(restoredGlossary.introVideoPath)
        val restoredOutro = File(restoredGlossary.outroVideoPath)
        assertTrue("Restored intro video should exist", restoredIntro.isFile)
        assertTrue("Restored outro video should exist", restoredOutro.isFile)
        assertArrayEquals(introBytes, restoredIntro.readBytes())
        assertArrayEquals(outroBytes, restoredOutro.readBytes())

        // Verify 2: Locked shots remapped and merged
        val lockedIds = repo.getLockedShotIds()
        assertTrue("Original locked shot should remain locked", shot1.id in lockedIds)
        assertTrue("Remapped imported shot should be locked", importedShot1.id in lockedIds)

        // Verify 3: Episode BGM copied into episode_bgm/ and readable via getEpisodeBgmPath
        val restoredBgmPath = repo.getEpisodeBgmPath(importedEp1.id)
        assertTrue("Restored BGM path should not be blank", restoredBgmPath.isNotBlank())
        val restoredBgmFile = File(restoredBgmPath)
        assertTrue(restoredBgmFile.isFile)
        assertEquals("episode_bgm", restoredBgmFile.parentFile?.name)
        assertArrayEquals(bgmBytes, restoredBgmFile.readBytes())

        // Verify 4: Shot take files copied into shot_takes/<newShotId>/
        val restoredTakeDir = File(testRootDir, "shot_takes/${importedShot1.id}")
        val restoredTakes = restoredTakeDir.listFiles()?.filter { it.isFile }.orEmpty()
        assertEquals(1, restoredTakes.size)
        assertArrayEquals(takeBytes, restoredTakes.first().readBytes())

        // Verify 5: Cost ledger remapped and appended safely
        val allLedgerEntries = repo.readActualCostLedgerEntries()
        assertEquals(3, allLedgerEntries.size)
        val importedShotLedger = allLedgerEntries.firstOrNull { it.shotId == importedShot1.id }
        assertNotNull("Expected remapped cost ledger entry for imported shot", importedShotLedger)
        assertEquals(3.6, importedShotLedger!!.amountCny, 0.001)
        assertEquals(3.6, repo.getProjectActualCostCny(importedProject.id), 0.001)
        val secondCopy = repo.importPortableProjectArchive(archiveZip).getOrThrow()
        assertEquals(3.6, repo.getProjectActualCostCny(secondCopy.id), 0.001)
        assertEquals(13.5, repo.summarizeActualCostLedger().totalAmountCny, 0.001)
        assertEquals(2, repo.readActualCostLedgerEntries().count { it.historicalCopy })

        // Verify 6: Last active episode ID remapped
        assertEquals(importedEp2.id, repo.getLastActiveEpisodeId(importedProject.id))
    }

    @Test
    fun interruptedImport_cleansUncommittedFilesAndReplaysCommittedLedgerOnce() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("重启恢复", DramaGenre.DOMINEERING_CEO, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val abandoned = "a".repeat(32)
        val committed = "b".repeat(32)
        val orphanAssets = File(testRootDir, "portable_assets_$abandoned").apply { mkdirs() }
        File(orphanAssets, "clip.mp4").writeText("unfinished")
        val journals = File(testRootDir, "portable_imports").apply { mkdirs() }
        File(journals, "$abandoned.json").writeText("{}")
        val record = PortableImportJournal(projectId = project.id, ledger = listOf(
            """{"id":"payment","timestamp":1,"shotId":"s","providerId":"p","providerName":"p","modelName":"m","action":"submit","durationSeconds":5,"amountCny":1.5}"""
        ))
        repeat(2) {
            val journal = File(journals, "$committed.json")
            journal.writeText(repo.repoJson.encodeToString(PortableImportJournal.serializer(), record))
            repo.recoverPortableImports()
            assertFalse(journal.exists())
        }
        assertFalse(orphanAssets.exists())
        assertEquals(1, repo.readActualCostLedgerEntries().size)
        assertEquals(1.5, repo.getProjectActualCostCny(project.id), 0.001)
    }

    @Test
    fun importAudioFirstChapter_supportsSrtSubtitlesAndRealPcmWavSilenceSplitting() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()
        val project = repo.createProject(
            title = "有声书漫剧工程",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "验证 SRT 字幕与 16-bit PCM WAV 静音切镜",
            visualStyle = "唯美二次元",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )

        // 1. Import via SRT subtitle text (with blank title to test default naming)
        val srtText = """
            1
            00:00:00,000 --> 00:00:03,800
            【旁白】深夜的城市霓虹在雨幕中闪烁。

            2
            00:00:03,800 --> 00:00:08,200
            林晚：你终于回来了，我等了你整整三年。

            3
            00:00:08,200 --> 00:00:12,500
            【旁白】门外雷声轰鸣，两人四目相对。
        """.trimIndent()

        val srtResult = repo.importAudioFirstChapter(
            projectId = project.id,
            title = "",
            audioFile = null,
            subtitleText = srtText,
            subtitleFormat = "srt",
            targetShotMs = 3_500L
        )
        assertTrue("SRT import failed: ${srtResult.exceptionOrNull()}", srtResult.isSuccess)
        val srtEpisode = srtResult.getOrThrow()
        assertEquals(1, srtEpisode.episodeNumber)
        assertEquals("第1章 · 有声书切镜", srtEpisode.title)
        assertEquals(srtText.trim(), srtEpisode.sourceNovelText)

        val persistedSrtEp = dao.getEpisode(srtEpisode.id)
        assertNotNull(persistedSrtEp)
        val srtShots = repo.observeEpisodeShots(srtEpisode.id).first()
        assertEquals(3, srtShots.size)
        assertEquals(listOf(1, 2, 3), srtShots.map { it.shotIndex })
        assertTrue(srtShots[0].narration.contains("深夜的城市霓虹"))
        assertTrue(srtShots[1].dialogue.contains("我等了你整整三年"))
        assertTrue(srtShots.all { it.durationSeconds >= 3 })

        // 2. Import via real 16-bit PCM WAV silence detection
        val wavFile = File(testRootDir, "chapter2_audiobook.wav")
        writeSpeechAndSilencePcmWav(
            outputFile = wavFile,
            sampleRate = 16_000,
            segments = listOf(
                2_400L to true,
                600L to false,
                2_400L to true,
                600L to false,
                2_400L to true
            )
        )

        val beforeDirs = repo.audioDir.listFiles().orEmpty().toSet()
        val outOfRange = repo.importAudioFirstChapter(project.id, "越界", wavFile, srtText, "srt")
        assertTrue(outOfRange.exceptionOrNull()?.message.orEmpty().contains("片段 3"))
        assertEquals(beforeDirs, repo.audioDir.listFiles().orEmpty().toSet())
        assertEquals(listOf(srtEpisode.id), dao.getProjectEpisodes(project.id).map { it.id })
        val wavResult = repo.importAudioFirstChapter(
            projectId = project.id,
            title = "第二章 雨夜独白",
            audioFile = wavFile,
            subtitleText = null,
            subtitleFormat = null,
            targetShotMs = 3_000L,
            enrichPromptsWithLlm = false
        )
        assertTrue("WAV silence import failed: ${wavResult.exceptionOrNull()}", wavResult.isSuccess)
        val wavEpisode = wavResult.getOrThrow()
        assertEquals(2, wavEpisode.episodeNumber)
        assertEquals("第二章 雨夜独白", wavEpisode.title)

        val wavShots = repo.observeEpisodeShots(wavEpisode.id).first()
        assertTrue("Expected at least 2 silence-split shots, got ${wavShots.size}", wavShots.size >= 2)
        wavShots.forEach { shot ->
            assertTrue("Clipped audio path should not be blank", shot.localAudioPath.isNotBlank())
            val clip = File(shot.localAudioPath)
            assertTrue("Clipped wav should exist: ${shot.localAudioPath}", clip.isFile && clip.length() > 44L)
            assertTrue("Shot audioDurationMs should be positive", shot.audioDurationMs > 0L)
        }

        // 3. Empty input returns explicit failure
        val emptyResult = repo.importAudioFirstChapter(
            projectId = project.id,
            title = "空章节",
            audioFile = null,
            subtitleText = "   "
        )
        assertTrue(emptyResult.isFailure)
    }

    @Test
    fun repositoryDaoProjections_returnExactEpisodeAndProjectShotAggregates() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()

        val projA = repo.createProject("项目A", DramaGenre.AI_COMIC, "A", "电影", "local_demo")
        val projB = repo.createProject("项目B", DramaGenre.GOD_OF_WAR, "B", "写实", "local_demo")
        val projEmpty = repo.createProject("空项目C", DramaGenre.ANCIENT_MYSTERY, "C", "古风", "local_demo")

        val epA1 = Episode(id = "ep_a_1", projectId = projA.id, episodeNumber = 1, title = "A-1", synopsis = "", hookEnding = "")
        val epA2 = Episode(id = "ep_a_2", projectId = projA.id, episodeNumber = 2, title = "A-2", synopsis = "", hookEnding = "")
        val epB1 = Episode(id = "ep_b_1", projectId = projB.id, episodeNumber = 1, title = "B-1", synopsis = "", hookEnding = "")
        dao.upsertEpisodes(listOf(epA1.toEntity(), epA2.toEntity(), epB1.toEntity()))

        // Insert shots out of shotIndex order
        dao.upsertShots(
            listOf(
                makeDomainShot("sa1_3", projA.id, epA1.id, 3, ShotStatus.FAILED, "").toEntity(),
                makeDomainShot("sa1_1", projA.id, epA1.id, 1, ShotStatus.COMPLETED, "/v/a1_1.mp4").toEntity(),
                makeDomainShot("sa1_2", projA.id, epA1.id, 2, ShotStatus.COMPLETED, "").toEntity(),
                makeDomainShot("sa1_4", projA.id, epA1.id, 4, ShotStatus.COMPLETED, "/v/a1_4.mp4").toEntity(),
                makeDomainShot("sa2_1", projA.id, epA2.id, 1, ShotStatus.DRAFT, "").toEntity(),
                makeDomainShot("sa2_2", projA.id, epA2.id, 2, ShotStatus.FAILED, "").toEntity(),
                makeDomainShot("sb1_1", projB.id, epB1.id, 1, ShotStatus.COMPLETED, "/v/b1_1.mp4").toEntity(),
                makeDomainShot("sb1_2", projB.id, epB1.id, 2, ShotStatus.POLLING, "").toEntity()
            )
        )

        // 1. observeEpisodeShots ordered strictly by shotIndex ASC
        val orderedEpA1Shots = repo.observeEpisodeShots(epA1.id).first()
        assertEquals(listOf(1, 2, 3, 4), orderedEpA1Shots.map { it.shotIndex })
        assertEquals(listOf("sa1_1", "sa1_2", "sa1_3", "sa1_4"), orderedEpA1Shots.map { it.id })

        // 2. observeProjectEpisodeProgress & getProjectEpisodeProgress
        val expectedProjA = mapOf(
            epA1.id to EpisodeShotProgressRow(episodeId = epA1.id, totalShots = 4, completedShots = 2, failedShots = 1),
            epA2.id to EpisodeShotProgressRow(episodeId = epA2.id, totalShots = 2, completedShots = 0, failedShots = 1)
        )
        assertEquals(expectedProjA, repo.observeProjectEpisodeProgress(projA.id).first())
        assertEquals(expectedProjA, repo.getProjectEpisodeProgress(projA.id))
        assertTrue(repo.getProjectEpisodeProgress(projEmpty.id).isEmpty())

        // 3. observeAllProjectShotProgress
        val allProgress = repo.observeAllProjectShotProgress().first()
        assertEquals(
            mapOf(
                projA.id to ProjectShotProgressRow(projectId = projA.id, totalShots = 6, completedShots = 2, failedShots = 2),
                projB.id to ProjectShotProgressRow(projectId = projB.id, totalShots = 2, completedShots = 1, failedShots = 0)
            ),
            allProgress
        )
    }

    private fun makeDomainShot(
        id: String,
        projectId: String,
        episodeId: String,
        shotIndex: Int,
        status: ShotStatus,
        localVideoPath: String
    ): StoryboardShot = StoryboardShot(
        id = id,
        episodeId = episodeId,
        projectId = projectId,
        shotIndex = shotIndex,
        scale = ShotScale.MS,
        cameraMovement = CameraMovement.PUSH_IN,
        characterIds = emptyList(),
        visualPrompt = "分镜画面 $shotIndex",
        dialogue = "台词 $shotIndex",
        emotionMood = "紧张",
        durationSeconds = 5,
        providerId = VideoProviderType.LOCAL_DEMO.id,
        status = status,
        progressPercent = if (status == ShotStatus.COMPLETED) 100 else 0,
        localVideoPath = localVideoPath,
        updatedAt = 1000L + shotIndex
    )

    private fun writeSpeechAndSilencePcmWav(
        outputFile: File,
        sampleRate: Int,
        segments: List<Pair<Long, Boolean>>
    ) {
        val totalSamples = segments.sumOf { (ms, _) -> ((sampleRate.toLong() * ms) / 1000L).toInt() }
        val pcmDataSize = totalSamples * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + pcmDataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(1) // mono
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmDataSize)
        }.array()

        val pcmBuffer = ByteBuffer.allocate(pcmDataSize).order(ByteOrder.LITTLE_ENDIAN)
        var sampleCursor = 0
        for ((durationMs, isTone) in segments) {
            val count = ((sampleRate.toLong() * durationMs) / 1000L).toInt()
            for (i in 0 until count) {
                val sample: Short = if (isTone) {
                    val t = sampleCursor.toDouble() / sampleRate.toDouble()
                    (sin(2.0 * PI * 440.0 * t) * 16000.0).toInt().toShort()
                } else {
                    0
                }
                pcmBuffer.putShort(sample)
                sampleCursor++
            }
        }

        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { fos ->
            fos.write(header)
            fos.write(pcmBuffer.array())
        }
    }
}
