package com.huangguo.drama.data

import android.content.Context
import android.graphics.BitmapFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.CloudTtsService
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.LipSyncService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.data.remote.ProviderCircuitBreaker
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.BuiltInSfxSynthesizer
import com.huangguo.drama.media.EpisodeMediaComposer
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.ExportQualityPreset
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import com.huangguo.drama.media.RenderFingerprintCache
import com.huangguo.drama.media.ShotRenderSegment
import com.huangguo.drama.testutil.mp4HeaderFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Wave7RepoCoreFixesTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val lenientJson = Json { ignoreUnknownKeys = true }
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
        testRootDir = File(context.cacheDir, "wave7_repo_core_${UUID.randomUUID().toString().take(8)}").apply {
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

    private data class RepoFixture(
        val repository: DramaRepository,
        val configStore: SecureConfigStore,
        val exportsDir: File,
        val shotsDir: File,
        val keyframesDir: File,
        val audioDir: File
    )

    private fun buildFixture(subDir: String = "repo"): RepoFixture {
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
            ): VideoTaskSubmission {
                val outFile = File(shotsDir, "gen_${request.shotId}_${System.nanoTime()}.mp4").apply {
                    writeBytes(mp4HeaderFixture())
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
        val repository = DramaRepository(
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
        return RepoFixture(repository, configStore, exportsDir, shotsDir, keyframesDir, audioDir)
    }

    @Test
    fun `selectShotTake clears lipSyncedVideoPath on non-lipsync take and restores on lipsync take`() = runTest {
        val fx = buildFixture("lipsync_select")
        val project = fx.repository.createProject("口型切换", DramaGenre.ANCIENT_MYSTERY, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode(id = "ep_lip_1", projectId = project.id, episodeNumber = 1, title = "第一集", synopsis = "测试")
        db.dramaDao().upsertEpisode(ep.toEntity())

        val origVideo = File(fx.shotsDir, "orig_shot.mp4").apply { writeBytes(ByteArray(64) { 1 }) }
        val lipVideo = File(fx.shotsDir, "lipsync_shot.mp4").apply { writeBytes(ByteArray(64) { 2 }) }

        val shot = StoryboardShot(
            id = "shot_lip_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "特写对话",
            dialogue = "真相只有一个",
            localVideoPath = lipVideo.absolutePath,
            lipSyncedVideoPath = lipVideo.absolutePath,
            status = ShotStatus.COMPLETED,
            progressPercent = 100
        )
        db.dramaDao().upsertShot(shot.toEntity())

        val origTake = ShotTake(
            id = "take_pre_lipsync_001",
            shotId = shot.id,
            projectId = project.id,
            providerId = VideoProviderType.LOCAL_DEMO.id,
            localVideoPath = origVideo.absolutePath,
            isSelected = false,
            note = "对口型前原视频备份"
        )
        val lipTake = ShotTake(
            id = "take_lipsync_002",
            shotId = shot.id,
            projectId = project.id,
            providerId = VideoProviderType.LOCAL_DEMO.id,
            localVideoPath = lipVideo.absolutePath,
            isSelected = true,
            note = "对口型成片"
        )
        db.dramaDao().upsertShotTake(origTake.toEntity())
        db.dramaDao().upsertShotTake(lipTake.toEntity())

        // Switch to non-lipsync take -> lipSyncedVideoPath must be cleared
        fx.repository.selectShotTake(shot.id, origTake)
        val afterOrig = db.dramaDao().getShot(shot.id)!!.toDomain()
        assertEquals(origVideo.absolutePath, afterOrig.localVideoPath)
        assertEquals("", afterOrig.lipSyncedVideoPath)

        // Switch back to lipsync take -> lipSyncedVideoPath must be synced
        fx.repository.selectShotTake(shot.id, lipTake)
        val afterLip = db.dramaDao().getShot(shot.id)!!.toDomain()
        assertEquals(lipVideo.absolutePath, afterLip.localVideoPath)
        assertEquals(lipVideo.absolutePath, afterLip.lipSyncedVideoPath)
    }

    @Test
    fun `applyLipSyncToShot zeroes audioOffsetMs registers take and generateShotAudio rolls back lipsync`() = runTest {
        val fx = buildFixture("lipsync_audio")
        val server = MockWebServer()
        server.start()
        try {
            val videoUrl = server.url("/synced.mp4").toString()
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"video":{"url":"$videoUrl"}}""")
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(com.huangguo.drama.testutil.mp4HeaderFixture(96)))
            )

            fx.configStore.saveLipSyncConfig(
                LipSyncModelConfig(
                    providerType = LipSyncProviderType.FAL_LATENTSYNC,
                    baseUrl = server.url("/").toString().trimEnd('/'),
                    apiKey = "test-key"
                )
            )
            fx.configStore.saveTtsConfig(
                TtsModelConfig(
                    providerType = TtsProviderType.LOCAL_SYNTH_TTS,
                    defaultVoiceId = "zh_male_calm"
                )
            )

            val project = fx.repository.createProject("对口型测试", DramaGenre.DOMINEERING_CEO, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
            val ep = Episode(id = "ep_lip_2", projectId = project.id, episodeNumber = 1, title = "第一集", synopsis = "测试")
            db.dramaDao().upsertEpisode(ep.toEntity())

            val origVideo = File(fx.shotsDir, "orig_before_lip.mp4").apply { writeBytes(ByteArray(80) { 3 }) }
            val shot = StoryboardShot(
                id = "shot_lip_2",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "人物说话特写",
                dialogue = "明天一早出发",
                remoteVideoUrl = "https://cdn.example.com/orig.mp4",
                localVideoPath = origVideo.absolutePath,
                audioOffsetMs = 450L,
                status = ShotStatus.COMPLETED,
                progressPercent = 100
            )
            db.dramaDao().upsertShot(shot.toEntity())

            val synced = fx.repository.applyLipSyncToShot(shot.id, "https://cdn.example.com/voice.wav").getOrThrow()
            assertEquals(0L, synced.audioOffsetMs)
            assertTrue(synced.lipSyncedVideoPath.isNotBlank())
            assertEquals(synced.lipSyncedVideoPath, synced.localVideoPath)

            val takesAfterLip = db.dramaDao().getShotTakes(shot.id).map { it.toDomain() }
            assertTrue("应登记对口型成片 Take", takesAfterLip.any { it.id.startsWith("take_lipsync_") && it.isSelected })
            assertTrue("应保留对口型前原视频备份 Take", takesAfterLip.any { it.localVideoPath == origVideo.absolutePath })

            // Re-generating audio must roll back to original video and clear lipSyncedVideoPath
            val revoiced = fx.repository.generateShotAudio(shot.id).getOrThrow()
            assertEquals("", revoiced.lipSyncedVideoPath)
            assertEquals(origVideo.absolutePath, revoiced.localVideoPath)
            assertTrue(revoiced.localAudioPath.isNotBlank())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `splitEpisodeInHalf migrates second-half shots to new episode and reindexes atomically`() = runTest {
        val fx = buildFixture("split_ep")
        val project = fx.repository.createProject("拆分测试", DramaGenre.ANCIENT_MYSTERY, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode(
            id = "ep_split_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一章",
            synopsis = "测试",
            sourceNovelText = "第一段很长的剧情内容描述主角夜探古宅发现密室。\n\n第二段主角在密室中遭遇伏击展开激烈追逐。"
        )
        db.dramaDao().upsertEpisode(ep.toEntity())
        val shots = (1..4).map { idx ->
            StoryboardShot(
                id = "shot_sp_$idx",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = idx,
                visualPrompt = "镜头 $idx",
                dialogue = ""
            )
        }
        db.dramaDao().upsertShots(shots.map { it.toEntity() })

        // Visual placeholders carry no source offsets: the user must confirm the boundary.
        val request = fx.repository.splitEpisodeInHalf(ep.id).exceptionOrNull() as ChapterCutRequired
        assertEquals(4, db.dramaDao().getEpisodeShots(ep.id).size)
        val (firstEp, secondEp) = request.confirm(2).getOrThrow()
        val firstShots = db.dramaDao().getEpisodeShots(firstEp.id).map { it.toDomain() }.sortedBy { it.shotIndex }
        val secondShots = db.dramaDao().getEpisodeShots(secondEp.id).map { it.toDomain() }.sortedBy { it.shotIndex }

        assertEquals(listOf("shot_sp_1", "shot_sp_2"), firstShots.map { it.id })
        assertEquals(listOf(1, 2), firstShots.map { it.shotIndex })
        assertEquals(listOf("shot_sp_3", "shot_sp_4"), secondShots.map { it.id })
        assertEquals(listOf(1, 2), secondShots.map { it.shotIndex })
    }

    @Test
    fun `generateAllShotsInEpisode reports missing locked video and archives previous takes`() = runTest {
        val fx = buildFixture("gen_all")
        val project = fx.repository.createProject("批量生成", DramaGenre.GOD_OF_WAR, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode(id = "ep_gen_1", projectId = project.id, episodeNumber = 1, title = "第一集", synopsis = "测试")
        db.dramaDao().upsertEpisode(ep.toEntity())

        val oldDraftVideo = File(fx.shotsDir, "old_draft_s2.mp4").apply { writeBytes(ByteArray(64) { 9 }) }
        val s1 = StoryboardShot(
            id = "shot_locked_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "已锁定分镜",
            dialogue = "",
            status = ShotStatus.DRAFT
        )
        val s2 = StoryboardShot(
            id = "shot_unlocked_2",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 2,
            visualPrompt = "未锁定分镜",
            dialogue = "",
            localVideoPath = oldDraftVideo.absolutePath,
            status = ShotStatus.FAILED
        )
        db.dramaDao().upsertShots(listOf(s1.toEntity(), s2.toEntity()))
        fx.repository.toggleShotLocked(s1.id)

        val (ok, fail) = fx.repository.generateAllShotsInEpisode(ep.id, enableTailFrameChaining = true)
        assertEquals(1, ok)
        assertEquals(1, fail)

        val s1After = db.dramaDao().getShot(s1.id)!!.toDomain()
        assertEquals(ShotStatus.DRAFT, s1After.status)
        val s2After = db.dramaDao().getShot(s2.id)!!.toDomain()
        assertEquals(ShotStatus.COMPLETED, s2After.status)
        val archivedTakes = fx.repository.listShotTakes(s2.id)
        assertTrue("应通过 generateShotVideo 归档旧 Take", archivedTakes.isNotEmpty())
    }

    @Test
    fun `generateShotKeyframe forwards aspectRatio and extractStoryBibleFromNovel uses stratified sampling`() = runTest {
        val fx = buildFixture("kf_bible")
        fx.configStore.saveImageConfig(
            ImageModelConfig(providerType = ImageProviderType.LOCAL_KEYFRAME)
        )
        val project = fx.repository.createProject("画幅与圣经", DramaGenre.GOD_OF_WAR, "梗概", "写实电影", VideoProviderType.LOCAL_DEMO.id)
        fx.repository.updateProjectProductionSettings(project.id, aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio, narratorVoiceId = "zh_male_calm", storyBibleNotes = "")

        val ep1 = Episode(id = "ep_b1", projectId = project.id, episodeNumber = 1, title = "开篇", synopsis = "开篇", sourceNovelText = "A".repeat(5000) + "林砚舟走进天穹大厅。")
        val ep2 = Episode(id = "ep_b2", projectId = project.id, episodeNumber = 2, title = "中段", synopsis = "中段", sourceNovelText = "B".repeat(5000) + "苏晚在老宅书房密谈。")
        val ep3 = Episode(id = "ep_b3", projectId = project.id, episodeNumber = 3, title = "尾声", synopsis = "尾声", sourceNovelText = "C".repeat(5000) + "顾沉舟在江边码头决战。")
        db.dramaDao().upsertEpisodes(listOf(ep1.toEntity(), ep2.toEntity(), ep3.toEntity()))

        val sample = fx.repository.buildStratifiedNovelSample(listOf(ep1, ep2, ep3), "", maxChars = 6000)
        assertTrue(sample.contains("【开篇采样】"))
        assertTrue(sample.contains("【中段采样】"))
        assertTrue(sample.contains("【尾声采样】"))
        assertTrue(sample.contains("顾沉舟在江边码头决战"))

        val shot = StoryboardShot(
            id = "shot_kf_16_9",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "宽屏全景",
            dialogue = ""
        )
        db.dramaDao().upsertShot(shot.toEntity())
        val updatedShot = fx.repository.generateShotKeyframe(shot.id).getOrThrow()
        val kfFile = File(updatedShot.keyframeLocalPath)
        assertTrue(kfFile.exists() && kfFile.length() > 0L)
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(kfFile.absolutePath, opts)
        assertTrue("16:9 关键帧应为横屏宽大于高 (${opts.outWidth}x${opts.outHeight})", opts.outWidth > opts.outHeight)
    }

    @Test
    fun `restoreEpisodeSnapshot validates 4 media paths and downgrades missing-video COMPLETED shots`() = runTest {
        val fx = buildFixture("restore_snap")
        val project = fx.repository.createProject("快照校验", DramaGenre.ANCIENT_MYSTERY, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode(id = "ep_snap_1", projectId = project.id, episodeNumber = 1, title = "第一集", synopsis = "测试")
        db.dramaDao().upsertEpisode(ep.toEntity())

        val validVideo = File(fx.shotsDir, "exists_video.mp4").apply { writeBytes(ByteArray(64) { 4 }) }
        val missingVideo = File(fx.shotsDir, "missing_video.mp4").absolutePath
        val missingLip = File(fx.shotsDir, "missing_lip.mp4").absolutePath
        val missingKf = File(fx.keyframesDir, "missing_kf.png").absolutePath
        val missingAudio = File(fx.audioDir, "missing_audio.wav").absolutePath

        val shotMissing = StoryboardShot(
            id = "shot_missing",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "缺失媒体镜",
            localVideoPath = missingVideo,
            dialogue = "",
            lipSyncedVideoPath = missingLip,
            keyframeLocalPath = missingKf,
            localAudioPath = missingAudio,
            audioDurationMs = 3000L,
            status = ShotStatus.COMPLETED,
            progressPercent = 100
        )
        val shotValid = StoryboardShot(
            id = "shot_valid",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 2,
            visualPrompt = "有效媒体镜",
            dialogue = "",
            localVideoPath = validVideo.absolutePath,
            status = ShotStatus.COMPLETED,
            progressPercent = 100
        )
        db.dramaDao().upsertShots(listOf(shotMissing.toEntity(), shotValid.toEntity()))

        val snapshot = fx.repository.saveEpisodeSnapshot(project.id, ep.id, "v1").getOrThrow()
        val restored = fx.repository.restoreEpisodeSnapshot(ep.id, snapshot.id).getOrThrow()
        assertEquals(2, restored.size)

        val restoredMissing = restored.first { it.id == "shot_missing" }
        assertEquals(ShotStatus.DRAFT, restoredMissing.status)
        assertEquals(0, restoredMissing.progressPercent)
        assertEquals("", restoredMissing.localVideoPath)
        assertEquals("", restoredMissing.lipSyncedVideoPath)
        assertEquals("", restoredMissing.keyframeLocalPath)
        assertEquals("", restoredMissing.localAudioPath)
        assertEquals(0L, restoredMissing.audioDurationMs)

        val restoredValid = restored.first { it.id == "shot_valid" }
        assertEquals(ShotStatus.COMPLETED, restoredValid.status)
        assertEquals(validVideo.absolutePath, restoredValid.localVideoPath)
    }

    @Test
    fun `assembleEpisodeVideo reuses cached output via RenderFingerprintCache when unchanged`() = runTest {
        val fx = buildFixture("cache_hit")
        val project = fx.repository.createProject("缓存复用", DramaGenre.DOMINEERING_CEO, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode(id = "ep_cache_1", projectId = project.id, episodeNumber = 1, title = "第一集", synopsis = "测试")
        db.dramaDao().upsertEpisode(ep.toEntity())

        val shotVideo = File(fx.shotsDir, "shot_cache_1.mp4").apply { writeBytes(ByteArray(128) { 6 }) }
        val shot = StoryboardShot(
            id = "shot_cache_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "夜景街道",
            dialogue = "你好",
            durationSeconds = 4,
            localVideoPath = shotVideo.absolutePath,
            status = ShotStatus.COMPLETED,
            progressPercent = 100
        )
        db.dramaDao().upsertShot(shot.toEntity())

        val segment = ShotRenderSegment(
            videoFile = shotVideo,
            audioFile = null,
            dialogue = shot.dialogue,
            durationMs = 4000L,
            sfxCue = BuiltInSfxSynthesizer.inferSfxCue(shot.visualPrompt, shot.dialogue).id,
            transitionType = "cut"
        )
        val fingerprint = RenderFingerprintCache.computeFingerprint(
            segments = listOf(segment),
            burnSubtitles = true,
            bgmFile = null,
            bgmVolume = 0.22f,
            episodeBadgeText = "${project.title} · 第${ep.episodeNumber}集",
            normalizeResolution = true,
            hookBannerText = "",
            subtitleStyle = SubtitleStylePreset.fromId(ep.subtitleStyleId),
            respectVerticalSafeArea = false,
            coldOpenTitleText = "",
            includeCliffhangerEndCard = false,
            filmColorGrade = FilmColorGrade.NATURAL,
            aspectRatio = project.aspectRatio,
            watermarkText = "",
            qualityPreset = ExportQualityPreset.CINEMA_1080P,
            watermarkSignature = EpisodeMediaComposer.buildWatermarkSignature(watermarkText = ""),
            chapterCardSignature = EpisodeMediaComposer.buildChapterCardSignature(titleText = "")
        )
        val cachedMp4 = File(fx.exportsDir, "episode_${ep.id}_cached_prev.mp4").apply {
            writeBytes(ByteArray(256) { 11 })
        }
        assertTrue(RenderFingerprintCache.recordRenderedOutput(fingerprint, cachedMp4))

        val exportedPath = fx.repository.assembleEpisodeVideo(
            episodeId = ep.id,
            exportToGallery = false,
            reuseCachedIfUnchanged = true
        ).getOrThrow()

        assertEquals(cachedMp4.absolutePath, exportedPath)
    }

    @Test
    fun `wave4 cleanupObsoleteShotTakes point-queries dao and deletes obsolete ShotTakeEntity rows`() = runTest {
        val fx = buildFixture("wave4_takes")
        val project = fx.repository.createProject("清理Take", DramaGenre.ANCIENT_MYSTERY, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode(id = "ep_w4_1", projectId = project.id, episodeNumber = 1, title = "第一集", synopsis = "测试")
        db.dramaDao().upsertEpisode(ep.toEntity())

        val keepFile = File(fx.shotsDir, "keep_take.mp4").apply { writeBytes(ByteArray(128) { 1 }) }
        val dropFile = File(fx.shotsDir, "drop_take.mp4").apply { writeBytes(ByteArray(256) { 2 }) }
        val shot = StoryboardShot(
            id = "shot_w4_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "镜头",
            dialogue = "",
            localVideoPath = keepFile.absolutePath,
            status = ShotStatus.COMPLETED
        )
        db.dramaDao().upsertShot(shot.toEntity())
        db.dramaDao().upsertShotTake(
            ShotTake(id = "take_keep", shotId = shot.id, projectId = project.id, providerId = VideoProviderType.LOCAL_DEMO.id, localVideoPath = keepFile.absolutePath, isSelected = true).toEntity()
        )
        db.dramaDao().upsertShotTake(
            ShotTake(id = "take_drop", shotId = shot.id, projectId = project.id, providerId = VideoProviderType.LOCAL_DEMO.id, localVideoPath = dropFile.absolutePath, isSelected = false).toEntity()
        )

        val candidates = fx.repository.listShotTakeCandidates(shot.id)
        assertEquals(2, candidates.size)

        val report = fx.repository.cleanupObsoleteShotTakes(shot.id, "take_keep")
        assertEquals(1, report.deletedCount)
        assertFalse(dropFile.exists())
        assertTrue(keepFile.exists())

        val remainingTakes = db.dramaDao().getShotTakes(shot.id)
        assertEquals(listOf("take_keep"), remainingTakes.map { it.id })
    }

    @Test
    fun `ProjectBackupManager verifies streaming sha256 and cleans up orphan files on parse or integrity failure`() {
        val backupDir = File(testRootDir, "backup_sha").apply { mkdirs() }
        val charImg = File(backupDir, "hero.png").apply { writeBytes(ByteArray(128) { idx -> (idx * 3).toByte() }) }
        val project = DramaProject(id = "p_sha", title = "校验工程", genre = DramaGenre.ANCIENT_MYSTERY, logline = "测试")
        val chars = listOf(CharacterAsset(id = "c1", projectId = project.id, name = "林默", roleTag = "主角", appearancePrompt = "黑发青年", wardrobePrompt = "风衣", referenceImageUrl = charImg.absolutePath))
        val zipFile = File(backupDir, "archive.zip")

        ProjectBackupManager.exportPortableArchiveZip(
            project = project,
            characters = chars,
            scenes = emptyList(),
            episodes = emptyList(),
            shots = emptyList(),
            outputZipFile = zipFile
        )

        // Verify manifest contains minSupportedArchiveVersion & entrySha256
        val manifestText = ZipFile(zipFile).use { zf ->
            zf.getInputStream(zf.getEntry("sidecar/manifest.json")).readBytes().toString(Charsets.UTF_8)
        }
        val manifest = lenientJson.decodeFromString<PortableArchiveSidecarManifest>(manifestText)
        assertEquals(ProjectBackupManager.ARCHIVE_VERSION_V2, manifest.minSupportedArchiveVersion)
        assertTrue(manifest.entrySha256.containsKey("project_backup.json"))
        assertTrue(manifest.entrySha256.keys.any { it.startsWith("assets/") })

        // Valid import succeeds
        val okTargetDir = File(backupDir, "import_ok")
        val imported = ProjectBackupManager.importPortableArchiveZip(zipFile, okTargetDir)
        assertEquals("校验工程", imported.project.title)

        // Tamper asset entry inside zip -> import fails and restores any pre-existing destination file.
        val tamperedZip = File(backupDir, "tampered.zip")
        ZipInputStream(FileInputStream(zipFile)).use { zis ->
            ZipOutputStream(FileOutputStream(tamperedZip)).use { zos ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val bytes = zis.readBytes()
                    zos.putNextEntry(ZipEntry(entry.name))
                    if (entry.name.startsWith("assets/")) {
                        val modified = bytes.copyOf()
                        modified[0] = (modified[0].toInt() xor 0xFF).toByte()
                        zos.write(modified)
                    } else {
                        zos.write(bytes)
                    }
                    zos.closeEntry()
                    zis.closeEntry()
                }
            }
        }
        val tamperedTargetDir = File(backupDir, "import_tampered")
        val archiveAssetName = ZipFile(zipFile).use { zf ->
            java.util.Collections.list(zf.entries()).first { it.name.startsWith("assets/") }.name
        }
        val preExistingAsset = File(tamperedTargetDir, archiveAssetName).apply {
            parentFile?.mkdirs()
            writeBytes("pre-existing-user-data".toByteArray())
        }
        val preExistingBytes = preExistingAsset.readBytes()
        var tamperedFailed = false
        try {
            ProjectBackupManager.importPortableArchiveZip(tamperedZip, tamperedTargetDir)
        } catch (_: IOException) {
            tamperedFailed = true
        }
        assertTrue("篡改条目应触发 SHA-256 校验失败", tamperedFailed)
        assertTrue("校验失败后应还原目标目录中原有资源", preExistingAsset.isFile)
        assertArrayEquals(preExistingBytes, preExistingAsset.readBytes())
        val remainingTamperedFiles = tamperedTargetDir.walkTopDown().filter { it.isFile }.toList()
        assertEquals("校验失败后不应残留临时或孤儿文件: $remainingTamperedFiles", 1, remainingTamperedFiles.size)

        // Corrupt project_backup.json -> fails during JSON parse and cleans up already-extracted asset files
        val badJsonZip = File(backupDir, "bad_json.zip")
        ZipOutputStream(FileOutputStream(badJsonZip)).use { zos ->
            zos.putNextEntry(ZipEntry("assets/char_img_c1_hero.png"))
            zos.write(ByteArray(64) { 7 })
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("project_backup.json"))
            zos.write("{not valid json".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        val badJsonTargetDir = File(backupDir, "import_bad_json")
        var badJsonFailed = false
        try {
            ProjectBackupManager.importPortableArchiveZip(badJsonZip, badJsonTargetDir)
        } catch (_: IllegalArgumentException) {
            badJsonFailed = true
        }
        assertTrue(badJsonFailed)
        val remainingBadJsonFiles = badJsonTargetDir.walkTopDown().filter { it.isFile }.toList()
        assertTrue("JSON 解析失败后不应残留孤儿文件: $remainingBadJsonFiles", remainingBadJsonFiles.isEmpty())
    }

    @Test
    fun `ContinuityStateStore uses write-through lastModified cache and sorts directives descending`() {
        val dir = File(testRootDir, "cont_cache")
        val store = ContinuityStateStore(dir)

        val ep1Entry = ContinuityEntry(
            id = "e1",
            projectId = "p1",
            category = ContinuityCategory.COSTUME,
            subjectName = "林默",
            description = "第1集旧白色衬衫",
            startEpisodeIndex = 1,
            updatedAtMs = 1000L
        )
        val ep8Entry = ContinuityEntry(
            id = "e8",
            projectId = "p1",
            category = ContinuityCategory.COSTUME,
            subjectName = "林默",
            description = "第8集最新染血黑色风衣",
            startEpisodeIndex = 8,
            updatedAtMs = 8000L
        )
        store.upsertEntry(ep1Entry)
        store.upsertEntry(ep8Entry)

        // Cached read
        assertEquals(2, store.listEntries("p1").size)

        // External file modification with updated mtime invalidates cache
        val storeFile = File(dir, "continuity_p1.json")
        val onlyEp8Json = ContinuityStateStore.encodePayloadJson("p1", listOf(ep8Entry))
        storeFile.writeText(onlyEp8Json, Charsets.UTF_8)
        storeFile.setLastModified(storeFile.lastModified() + 5000L)
        assertEquals(listOf("e8"), store.listEntries("p1").map { it.id })

        // formatPromptDirectives prioritizes latest episode first
        val formatted = store.formatPromptDirectives(listOf(ep1Entry, ep8Entry))
        val idxEp8 = formatted.indexOf("第8集最新染血黑色风衣")
        val idxEp1 = formatted.indexOf("第1集旧白色衬衫")
        assertTrue("最新集数状态应排在更靠前位置 (ep8=$idxEp8, ep1=$idxEp1)", idxEp8 in 0 until idxEp1)
    }

    @Test
    fun `PromptCompiler suppresses static outfitState on active COSTUME directive and keeps Runway pure English labels`() {
        val project = DramaProject(
            id = "p_pc",
            title = "测试剧",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "梗概",
            visualStyle = "cinematic live-action"
        )
        val charLin = CharacterAsset(
            id = "c_lin",
            projectId = project.id,
            name = "Lin Mo",
            roleTag = "Lead",
            appearancePrompt = "sharp eyes",
            wardrobePrompt = "classic trench coat",
            outfitState = "OLD_WHITE_SUIT_STATE"
        )
        val shot = StoryboardShot(
            id = "s_pc",
            episodeId = "e_pc",
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(charLin.id),
            visualPrompt = "Lin Mo walks through rain",
            dialogue = ""
        )
        val store = ContinuityStateStore(File(testRootDir, "pc_cont"))
        val costumeDirectives = store.formatPromptDirectives(
            listOf(
                ContinuityEntry(
                    id = "c_costume",
                    projectId = project.id,
                    category = ContinuityCategory.COSTUME,
                    subjectName = "Lin Mo",
                    description = "torn black leather jacket",
                    startEpisodeIndex = 5
                )
            )
        )
        val injuryOnlyDirectives = store.formatPromptDirectives(
            listOf(
                ContinuityEntry(
                    id = "c_injury",
                    projectId = project.id,
                    category = ContinuityCategory.INJURY_MAKEUP,
                    subjectName = "Lin Mo",
                    description = "bandage on left cheek",
                    startEpisodeIndex = 5
                )
            )
        )

        // Active COSTUME directive suppresses stale static outfitState in Chinese & Runway & Keyframe prompts
        val cnPrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = project,
            shot = shot,
            characters = listOf(charLin),
            continuityDirectives = costumeDirectives
        )
        assertFalse("活跃服装连续性应压制旧静态 outfitState", cnPrompt.contains("OLD_WHITE_SUIT_STATE"))
        assertTrue(cnPrompt.contains("torn black leather jacket"))

        val kfPrompt = PromptCompiler.compileKeyframePrompt(
            project = project,
            shot = shot,
            characters = listOf(charLin),
            continuityDirectives = costumeDirectives
        )
        assertFalse(kfPrompt.contains("OLD_WHITE_SUIT_STATE"))

        val runwayWithCostume = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.RUNWAY,
            project = project,
            shot = shot,
            characters = listOf(charLin),
            continuityDirectives = costumeDirectives
        )
        assertFalse(runwayWithCostume.contains("OLD_WHITE_SUIT_STATE"))
        assertFalse("Runway 提示词不应泄漏中文连续性标签", runwayWithCostume.contains("跨集服化道与状态连续性约束"))
        assertFalse("Runway 提示词不应泄漏中文分类括号", runwayWithCostume.contains("(服装)"))
        assertFalse("Runway 提示词不应泄漏中文着装标签", runwayWithCostume.contains("当前着装/连续性状态"))
        assertTrue(runwayWithCostume.contains("torn black leather jacket"))

        // Non-COSTUME directive keeps outfitState and uses English label in Runway
        val runwayWithInjury = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.RUNWAY,
            project = project,
            shot = shot,
            characters = listOf(charLin),
            continuityDirectives = injuryOnlyDirectives
        )
        assertTrue(runwayWithInjury.contains("current outfit state: OLD_WHITE_SUIT_STATE"))
        assertFalse(runwayWithInjury.contains("当前着装/连续性状态"))
        assertFalse(runwayWithInjury.contains("(伤妆)"))
    }

    @Test
    fun `importAudioFirstChapter handles non-WAV pre-decoding path cleanly`() = runTest {
        val fx = buildFixture("audio_first_decode")
        val project = fx.repository.createProject("有声书导入", DramaGenre.ANCIENT_MYSTERY, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)

        // Non-WAV fake MP3 file hits GainAndFadeAudioProcessor.ensurePcm16MonoWav before splitting
        val fakeMp3 = File(testRootDir, "chapter1.mp3").apply {
            writeBytes("ID3fake_mp3_payload".toByteArray(Charsets.UTF_8))
        }
        val nonWavResult = fx.repository.importAudioFirstChapter(
            projectId = project.id,
            title = "第一章",
            audioFile = fakeMp3,
            subtitleText = null
        )
        assertTrue("损坏的非 WAV 应在预解码阶段失败而非静默切空", nonWavResult.isFailure)

        // Subtitle-only import (audioFile = null) still succeeds
        val srt = "1\n00:00:00,000 --> 00:00:03,000\n夜色降临，主角推开大门。\n\n2\n00:00:03,000 --> 00:00:06,000\n屋内传来急促的脚步声。\n"
        val srtResult = fx.repository.importAudioFirstChapter(
            projectId = project.id,
            title = "字幕切镜章",
            audioFile = null,
            subtitleText = srt,
            subtitleFormat = "srt"
        )
        assertTrue("纯字幕切镜应成功: ${srtResult.exceptionOrNull()}", srtResult.isSuccess)
    }
}
