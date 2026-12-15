package com.huangguo.drama.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.media.MediaMetadataRetriever
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import com.huangguo.drama.data.local.AndroidKeystoreCipher
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecretCipher
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.SeedDataFactory
import com.huangguo.drama.data.local.StoryboardShotEntity
import com.huangguo.drama.data.local.TheaterDramaEntity
import com.huangguo.drama.data.local.TheaterEpisodeEntity
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.AdapterException
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.ImageHostUploader
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.LocalDemoVideoAdapter
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.huangguo.drama.testutil.VideoDownloadServer
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
class DramaRepositoryAndStoreTest {
    @get:Rule
    val videoServer = VideoDownloadServer()

    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = File(context.cacheDir, "repo_test_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        ShadowMediaMetadataRetriever.reset()
        db.close()
        testRootDir.deleteRecursively()
    }

    private fun createPlayableStubMp4(name: String, durationMs: Long = 5_000L): File {
        val file = File(testRootDir, name).apply {
            writeBytes(ByteArray(64).apply { "ftypisom".toByteArray().copyInto(this, 4) })
        }
        ShadowMediaMetadataRetriever.addMetadata(file.absolutePath, MediaMetadataRetriever.METADATA_KEY_DURATION, durationMs.toString())
        ShadowMediaMetadataRetriever.addMetadata(file.absolutePath, MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH, "1280")
        ShadowMediaMetadataRetriever.addMetadata(file.absolutePath, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT, "720")
        return file
    }

    private fun buildRepository(
        database: DramaDatabase = db,
        configStore: SecureConfigStore = SecureConfigStore(context)
    ): DramaRepository {
        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val theaterCacheDir = File(testRootDir, "theater_cache").apply { mkdirs() }
        val exportsDir = File(testRootDir, "exports").apply { mkdirs() }
        val keyframesDir = File(testRootDir, "keyframes").apply { mkdirs() }
        val okHttpClient = OkHttpClient()
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val synthesizer = LocalDramaVideoSynthesizer()
        val registry = VideoModelAdapterRegistry(
            listOf(LocalDemoVideoAdapter(synthesizer, shotsDir))
        )
        val coordinator = VideoGenerationCoordinator(
            dao = database.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            httpClient = okHttpClient,
            shotsDir = shotsDir
        )
        return DramaRepository(
            dao = database.dramaDao(),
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
            keyframesDir = keyframesDir,
            roomDatabase = database
        )
    }

    @Test
    fun `migration 1 to 2 preserves existing data and creates new tables with defaults`() = runTest {
        val dbName = "migration_v1_v2_${UUID.randomUUID().toString().take(8)}.db"
        context.deleteDatabase(dbName)

        // 1) Create a real v1 SQLite database matching schemas/1.json
        val v1Helper = object : SQLiteOpenHelper(context, dbName, null, 1) {
            override fun onCreate(sqLiteDb: SQLiteDatabase) {
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `drama_projects` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `genreName` TEXT NOT NULL, `logline` TEXT NOT NULL, `visualStyle` TEXT NOT NULL, `aspectRatio` TEXT NOT NULL, `defaultProviderId` TEXT NOT NULL, `coverColorStart` INTEGER NOT NULL, `coverColorEnd` INTEGER NOT NULL, `isPublishedToTheater` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `character_assets` (`id` TEXT NOT NULL, `projectId` TEXT NOT NULL, `name` TEXT NOT NULL, `roleTag` TEXT NOT NULL, `appearancePrompt` TEXT NOT NULL, `wardrobePrompt` TEXT NOT NULL, `referenceImageUrl` TEXT NOT NULL, `voiceStyle` TEXT NOT NULL, `accentColor` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `episodes` (`id` TEXT NOT NULL, `projectId` TEXT NOT NULL, `episodeNumber` INTEGER NOT NULL, `title` TEXT NOT NULL, `synopsis` TEXT NOT NULL, `hookEnding` TEXT NOT NULL, `exportedVideoPath` TEXT NOT NULL, `exportedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `storyboard_shots` (`id` TEXT NOT NULL, `episodeId` TEXT NOT NULL, `projectId` TEXT NOT NULL, `shotIndex` INTEGER NOT NULL, `scaleName` TEXT NOT NULL, `cameraMovementName` TEXT NOT NULL, `characterIdsJson` TEXT NOT NULL, `visualPrompt` TEXT NOT NULL, `dialogue` TEXT NOT NULL, `emotionMood` TEXT NOT NULL, `durationSeconds` INTEGER NOT NULL, `firstFrameUrl` TEXT NOT NULL, `lastFrameUrl` TEXT NOT NULL, `providerId` TEXT NOT NULL, `modelName` TEXT NOT NULL, `statusName` TEXT NOT NULL, `progressPercent` INTEGER NOT NULL, `remoteTaskId` TEXT NOT NULL, `remoteVideoUrl` TEXT NOT NULL, `localVideoPath` TEXT NOT NULL, `errorMessage` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `theater_dramas` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `subtitle` TEXT NOT NULL, `genreName` TEXT NOT NULL, `totalEpisodes` INTEGER NOT NULL, `updatedEpisodes` INTEGER NOT NULL, `rating` REAL NOT NULL, `hotScoreLabel` TEXT NOT NULL, `modelBadge` TEXT NOT NULL, `rankNumber` INTEGER, `isFollowed` INTEGER NOT NULL, `isUserCreated` INTEGER NOT NULL, `sourceProjectId` TEXT, `coverPaletteStart` INTEGER NOT NULL, `coverPaletteEnd` INTEGER NOT NULL, `tagsJson` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `theater_episodes` (`id` TEXT NOT NULL, `dramaId` TEXT NOT NULL, `episodeNumber` INTEGER NOT NULL, `title` TEXT NOT NULL, `synopsis` TEXT NOT NULL, `videoUri` TEXT NOT NULL, `durationMs` INTEGER NOT NULL, `likesCount` INTEGER NOT NULL, `isLiked` INTEGER NOT NULL, `modelLabel` TEXT NOT NULL, `danmakuJson` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `task_logs` (`id` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, `providerName` TEXT NOT NULL, `shotId` TEXT NOT NULL, `action` TEXT NOT NULL, `httpCode` INTEGER NOT NULL, `success` INTEGER NOT NULL, `message` TEXT NOT NULL, `rawSnippet` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `watch_history` (`dramaId` TEXT NOT NULL, `lastEpisodeNumber` INTEGER NOT NULL, `watchedAt` INTEGER NOT NULL, PRIMARY KEY(`dramaId`))"
                )

                sqLiteDb.execSQL(
                    "INSERT INTO drama_projects VALUES ('p1','旧版短剧','GOD_OF_WAR','简介','赛博','9:16','local_demo',1,2,0,1000)"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO character_assets VALUES ('c1','p1','林渊','男主','冷峻','风衣','','低沉',1)"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO episodes VALUES ('e1','p1',1,'第1集','概要','悬念','',0)"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO storyboard_shots VALUES ('s1','e1','p1',1,'CU','PUSH_IN','[\"c1\"]','雨夜特写','台词','紧张',5,'','','local_demo','','DRAFT',0,'','','','',1000)"
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        v1Helper.writableDatabase.close()
        v1Helper.close()

        // 2) Open with Room v2 + MIGRATION_1_2 (validates full schema)
        val migratedDb = Room.databaseBuilder(context, DramaDatabase::class.java, dbName)
            .addMigrations(DramaDatabase.MIGRATION_1_2, DramaDatabase.MIGRATION_2_3, DramaDatabase.MIGRATION_3_4, DramaDatabase.MIGRATION_4_5)
            .allowMainThreadQueries()
            .build()

        try {
            val dao = migratedDb.dramaDao()
            val proj = dao.getProject("p1")?.toDomain()
            assertNotNull(proj)
            assertEquals("旧版短剧", proj?.title)

            val chars = dao.getCharacters("p1").map { it.toDomain() }
            assertEquals(1, chars.size)
            assertEquals("zh_male_calm", chars.first().voiceId)

            val ep = dao.getEpisode("e1")?.toDomain()
            assertNotNull(ep)
            assertEquals("悬疑燃向", ep?.bgmStyle)
            assertEquals(true, ep?.burnSubtitles)
            assertEquals("", ep?.storyMemorySummary)

            val shot = dao.getShot("s1")?.toDomain()
            assertNotNull(shot)
            assertEquals("", shot?.sceneId)
            assertEquals(0L, shot?.audioDurationMs)
            assertEquals("", shot?.remotePollEndpoint)

            // Verify new v2 tables work
            dao.upsertScene(SceneAsset("sc1", "p1", "雨夜天台", "霓虹雨夜").toEntity())
            assertEquals(1, dao.getScenes("p1").size)
            dao.upsertShotTake(
                ShotTake("tk1", "s1", "p1", "local_demo", "v1", "", "/tmp/a.mp4", true).toEntity()
            )
            assertEquals(1, dao.getShotTakes("s1").size)
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `entity toDomain mappers tolerate malformed json and unknown enums`() {
        val shotEntity = StoryboardShotEntity(
            id = "s_bad",
            episodeId = "e1",
            projectId = "p1",
            shotIndex = 1,
            scaleName = "INVALID_SCALE",
            cameraMovementName = "INVALID_CAM",
            characterIdsJson = "{not_a_list",
            visualPrompt = "prompt",
            dialogue = "line",
            emotionMood = "mood",
            durationSeconds = 5,
            firstFrameUrl = "",
            lastFrameUrl = "",
            providerId = "local_demo",
            modelName = "",
            statusName = "INVALID_STATUS",
            progressPercent = 0,
            remoteTaskId = "",
            remoteVideoUrl = "",
            localVideoPath = "",
            errorMessage = "",
            updatedAt = 0L
        )
        val shot = shotEntity.toDomain()
        assertEquals(ShotScale.MS, shot.scale)
        assertEquals(CameraMovement.PUSH_IN, shot.cameraMovement)
        assertEquals(ShotStatus.DRAFT, shot.status)
        assertTrue(shot.characterIds.isEmpty())

        val dramaEntity = TheaterDramaEntity(
            id = "d_bad",
            title = "t",
            subtitle = "s",
            genreName = "NO_SUCH_GENRE",
            totalEpisodes = 1,
            updatedEpisodes = 1,
            rating = 9.0f,
            hotScoreLabel = "",
            modelBadge = "",
            rankNumber = null,
            isFollowed = false,
            isUserCreated = false,
            sourceProjectId = null,
            coverPaletteStart = 0L,
            coverPaletteEnd = 0L,
            tagsJson = ""
        )
        val drama = dramaEntity.toDomain()
        assertEquals(DramaGenre.AI_COMIC, drama.genre)
        assertTrue(drama.tags.isEmpty())

        val epEntity = TheaterEpisodeEntity(
            id = "te_bad",
            dramaId = "d_bad",
            episodeNumber = 1,
            title = "ep1",
            synopsis = "",
            videoUri = "",
            durationMs = 5000L,
            likesCount = 10,
            isLiked = false,
            modelLabel = "",
            danmakuJson = "[broken"
        )
        assertTrue(epEntity.toDomain().danmakuList.isEmpty())
    }

    @Test
    fun `keystore cipher handles corrupted ciphertext and enforces plaintext fallback boundary`() {
        val strictCipher = AndroidKeystoreCipher(allowPlaintextFallback = false)
        assertEquals("", strictCipher.decrypt("enc_v1:!!!not-base64!!!"))
        assertEquals("", strictCipher.decrypt("enc_v1:AQID")) // shorter than 12-byte IV
        assertEquals("", strictCipher.decrypt("b64_v1:c2VjcmV0")) // rejected when fallback disabled

        var threwOnStrictEncrypt = false
        try {
            strictCipher.encrypt("sk-prod-secret")
        } catch (_: IllegalStateException) {
            threwOnStrictEncrypt = true
        }
        assertTrue("Expected strict cipher to refuse plaintext fallback in headless JVM", threwOnStrictEncrypt)

        val testCipher = AndroidKeystoreCipher(allowPlaintextFallback = true)
        val enc = testCipher.encrypt("sk-test-123456")
        assertEquals("sk-test-123456", testCipher.decrypt(enc))
    }

    @Test
    fun `secure config store saves all model configs and prevents concurrent lost updates`() = runTest {
        val store = SecureConfigStore(context)

        // Concurrent saves to different video providers must not overwrite each other
        val jobs = listOf(
            async {
                store.saveProviderConfig(
                    VideoModelConfig(providerType = VideoProviderType.SEEDANCE, apiKey = "key_seedance")
                )
            },
            async {
                store.saveProviderConfig(
                    VideoModelConfig(providerType = VideoProviderType.KLING, apiKey = "key_kling")
                )
            },
            async {
                store.saveProviderConfig(
                    VideoModelConfig(providerType = VideoProviderType.HAILUO, apiKey = "key_hailuo")
                )
            }
        )
        jobs.awaitAll()

        assertEquals("key_seedance", store.getProviderConfig(VideoProviderType.SEEDANCE.id).apiKey)
        assertEquals("key_kling", store.getProviderConfig(VideoProviderType.KLING.id).apiKey)
        assertEquals("key_hailuo", store.getProviderConfig(VideoProviderType.HAILUO.id).apiKey)

        // Verify Image, TTS, LipSync, ImageHost, LLM configs round-trip
        val imgCfg = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            apiKey = "img_key_1",
            size = "1080x1920"
        )
        val ttsCfg = TtsModelConfig(
            providerType = TtsProviderType.FISH_SPEECH,
            apiKey = "tts_key_1",
            defaultVoiceId = "zh_female_sweet",
            speed = 1.15f
        )
        val lipCfg = LipSyncModelConfig(
            providerType = LipSyncProviderType.KLING_LIPSYNC,
            apiKey = "lip_ak",
            secondaryKey = "lip_sk"
        )
        val hostCfg = ImageHostConfig(
            uploadUrl = "https://img.example.com/upload",
            apiKey = "host_key_1"
        )
        val llmCfg = LlmModelConfig(apiKey = "llm_key_1", modelName = "deepseek-reasoner")

        store.saveImageConfig(imgCfg)
        store.saveTtsConfig(ttsCfg)
        store.saveLipSyncConfig(lipCfg)
        store.saveImageHostConfig(hostCfg)
        store.saveLlmConfig(llmCfg)

        assertEquals(imgCfg, store.getImageConfig())
        assertEquals(ttsCfg, store.getTtsConfig())
        assertEquals(lipCfg, store.getLipSyncConfig())
        assertEquals(hostCfg, store.getImageHostConfig())
        assertEquals(llmCfg, store.getLlmConfig())

        // Invalid active provider falls back to local_demo
        store.setActiveDefaultProvider("non_existent_provider")
        assertEquals(VideoProviderType.LOCAL_DEMO.id, store.activeProviderIdFlow.first())

        // Corrupted decryption falls back safely to defaults
        val brokenCipher = object : SecretCipher {
            override fun encrypt(plainText: String): String = "broken"
            override fun decrypt(cipherText: String): String = "{corrupted_json"
        }
        val corruptedStore = SecureConfigStore(context, cipher = brokenCipher)
        assertEquals(VideoProviderType.entries.size, corruptedStore.getVideoConfigs().size)
        assertEquals(ImageModelConfig(), corruptedStore.getImageConfig())
        assertEquals(TtsModelConfig(), corruptedStore.getTtsConfig())
        assertEquals(LipSyncModelConfig(), corruptedStore.getLipSyncConfig())
        assertEquals(ImageHostConfig(), corruptedStore.getImageHostConfig())
    }

    @Test
    fun `deleteShot deleteScene and deleteProject clean up local media and orphan references`() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()

        val project = repo.createProject("清理测试剧", DramaGenre.CYBER_SCI_FI, "测试", "赛博", "local_demo")
        val sceneFile = File(testRootDir, "scene_bg.jpg").apply { writeText("img") }
        val scene = SceneAsset("sc_del", project.id, "雨夜街口", "霓虹", localImagePath = sceneFile.absolutePath)
        repo.saveScene(scene)

        val ep = Episode("ep_del", project.id, 1, "第1集", "简介")
        dao.upsertEpisode(ep.toEntity())

        val shotVid = File(testRootDir, "shot1.mp4").apply { writeText("video_bytes_1") }
        val shotKf = File(testRootDir, "shot1_kf.jpg").apply { writeText("kf_bytes") }
        val shotAudio = File(testRootDir, "shot1.wav").apply { writeText("audio_bytes") }
        val shotLip = File(testRootDir, "shot1_lip.mp4").apply { writeText("lip_bytes") }
        val takeVid = File(testRootDir, "take1.mp4").apply { writeText("take_bytes") }

        val shot1 = StoryboardShot(
            id = "shot_del_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "v1",
            dialogue = "d1",
            localVideoPath = shotVid.absolutePath,
            keyframeLocalPath = shotKf.absolutePath,
            localAudioPath = shotAudio.absolutePath,
            lipSyncedVideoPath = shotLip.absolutePath,
            status = ShotStatus.COMPLETED
        )
        val shot2 = StoryboardShot(
            id = "shot_keep_2",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 2,
            visualPrompt = "v2",
            dialogue = "d2",
            sceneId = scene.id
        )
        repo.saveShot(shot1)
        repo.saveShot(shot2)
        dao.upsertShotTake(
            ShotTake("take_del_1", shot1.id, project.id, "local_demo", "v1", "", takeVid.absolutePath, true).toEntity()
        )

        // 1) deleteScene removes scene image and clears sceneId on referencing shots
        repo.deleteScene(scene.id)
        assertFalse(sceneFile.exists())
        assertNull(dao.getScene(scene.id))
        assertEquals("", dao.getShot(shot2.id)?.sceneId)

        // 2) deleteShot removes shot, takes, and all associated local media files
        repo.deleteShot(shot1.id)
        assertNull(dao.getShot(shot1.id))
        assertTrue(dao.getShotTakes(shot1.id).isEmpty())
        assertFalse(shotVid.exists())
        assertFalse(shotKf.exists())
        assertFalse(shotAudio.exists())
        assertFalse(shotLip.exists())
        assertFalse(takeVid.exists())

        // 3) Publish episode then deleteProject cleans up exported video & published theater drama
        val exportedFile = createPlayableStubMp4("exported_ep1.mp4")
        dao.upsertEpisode(ep.copy(exportedVideoPath = exportedFile.absolutePath,
            exportedAt = checkNotNull(dao.getShot(shot2.id)).updatedAt + 1).toEntity())
        val pubRes = repo.publishEpisodeToTheater(project.id, ep.id)
        assertTrue(pubRes.isSuccess)
        val dramaId = pubRes.getOrThrow().id
        assertNotNull(dao.getTheaterDrama(dramaId))

        repo.deleteProject(project.id)
        assertNull(dao.getProject(project.id))
        assertTrue(dao.getProjectEpisodes(project.id).isEmpty())
        assertTrue(dao.getProjectShots(project.id).isEmpty())
        assertNull(dao.getTheaterDrama(dramaId))
        assertTrue(dao.getTheaterEpisodesByDrama(dramaId).isEmpty())
        assertFalse(exportedFile.exists())
    }

    @Test
    fun `published exports expire after render settings change and deleted theater episodes stay deleted`() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()
        val project = repo.createProject("横屏", DramaGenre.AI_COMIC, "开场", "写实", "local_demo")
        repo.updateProjectMetadata(project.id, project.title, project.genre, "16:9").getOrThrow()
        val file = createPlayableStubMp4("published.mp4")
        val episode = Episode("published", project.id, 1, "开篇", "旧稿", exportedVideoPath = file.path, exportedAt = 100L)
        val shot = StoryboardShot("published_shot", episode.id, project.id, 1, visualPrompt = "城市", dialogue = "",
            updatedAt = 50L)
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShot(shot.toEntity())
        repo.publishEpisodeToTheater(project.id, episode.id).getOrThrow()
        val stale = checkNotNull(dao.getTheaterEpisode("te_user_${episode.id}")).toDomain()
        assertTrue(stale.modelLabel.contains("16:9"))
        repo.saveProjectGlossary(project.id, ProjectGlossaryConfig(customNegativePrompt = "模糊"))
        assertEquals(file.path, dao.getEpisode(episode.id)?.exportedVideoPath)
        repo.saveProjectGlossary(project.id, ProjectGlossaryConfig(introVideoPath = file.path))
        assertEquals("", dao.getEpisode(episode.id)?.exportedVideoPath)
        assertTrue(repo.publishEpisodeToTheater(project.id, episode.id).isFailure)
        assertEquals(file.path, dao.getTheaterEpisode(stale.id)?.videoUri)
        dao.upsertEpisode(episode.toEntity())
        repo.updateProjectProductionSettings(project.id, "9:16", "", "")
        assertEquals("", dao.getEpisode(episode.id)?.exportedVideoPath)
        repo.deleteEpisode(episode.id)
        repo.appendDanmaku(stale, "迟到的弹幕")
        assertNull(dao.getTheaterEpisode(stale.id))
    }

    @Test
    fun `missing published film is never replaced by a demo on reopen`() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()
        val project = repo.createProject("旅途", DramaGenre.AI_COMIC, "开场", "写实", "local_demo")
        val film = createPlayableStubMp4("published_user.mp4")
        val episode = Episode("published_user", project.id, 1, "开篇", "雨夜", exportedVideoPath = film.path, exportedAt = 100L)
        dao.upsertEpisode(episode.toEntity())
        repo.publishEpisodeToTheater(project.id, episode.id).getOrThrow()
        val published = checkNotNull(dao.getTheaterEpisode("te_user_${episode.id}")).toDomain()
        assertTrue(film.path in repo.readyVideoUris.value)
        assertTrue(film.delete())
        for (instance in listOf(repo, buildRepository())) {
            instance.ensureTheaterEpisodeReady(published)
            assertFalse(film.exists())
            assertFalse(film.path in instance.readyVideoUris.value)
        }
        assertEquals(published.videoUri, dao.getTheaterEpisode(published.id)?.videoUri)
    }

    @Test
    fun `publishEpisodeToTheater and danmaku or like updates preserve state without stale overwrites`() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()

        val project = repo.createProject("逆袭短剧", DramaGenre.GOD_OF_WAR, "高燃反转", "电影感", "local_demo")
        val ep1Video = createPlayableStubMp4("pub_ep1.mp4")
        val ep2Video = createPlayableStubMp4("pub_ep2.mp4")
        val ep1 = Episode("ep_pub_1", project.id, 1, "第1集", "开篇", exportedVideoPath = ep1Video.absolutePath)
        val ep2 = Episode("ep_pub_2", project.id, 2, "第2集", "高潮", exportedVideoPath = ep2Video.absolutePath)
        dao.upsertEpisodes(listOf(ep1.toEntity(), ep2.toEntity()))

        val drama1 = repo.publishEpisodeToTheater(project.id, ep1.id).getOrThrow()
        assertEquals(1, drama1.updatedEpisodes)
        assertEquals(2, drama1.totalEpisodes)

        val theaterEpId = "te_user_${ep1.id}"
        val initialTheaterEp = dao.getTheaterEpisode(theaterEpId)!!.toDomain()

        // Toggle like, then append danmaku using STALE snapshot -> like must NOT be overwritten
        repo.toggleLikeEpisode(initialTheaterEp)
        repo.appendDanmaku(initialTheaterEp, "第一条弹幕")
        repo.appendDanmaku(initialTheaterEp, "第二条弹幕")

        val afterUpdates = dao.getTheaterEpisode(theaterEpId)!!.toDomain()
        assertTrue(afterUpdates.isLiked)
        assertEquals(initialTheaterEp.likesCount + 1, afterUpdates.likesCount)
        assertTrue(afterUpdates.danmakuList.any { it.text == "第一条弹幕" })
        assertTrue(afterUpdates.danmakuList.any { it.text == "第二条弹幕" })

        // Re-publishing ep1 and publishing ep2 preserves ep1 likes/danmaku and keeps ordering
        repo.publishEpisodeToTheater(project.id, ep1.id).getOrThrow()
        val drama2 = repo.publishEpisodeToTheater(project.id, ep2.id).getOrThrow()
        assertEquals(2, drama2.updatedEpisodes)

        val orderedEps = dao.getTheaterEpisodesByDrama(drama2.id).map { it.toDomain() }
        assertEquals(listOf(1, 2), orderedEps.map { it.episodeNumber })
        assertTrue(orderedEps.first().isLiked)
        assertEquals(afterUpdates.likesCount, orderedEps.first().likesCount)
        assertEquals(afterUpdates.danmakuList.size, orderedEps.first().danmakuList.size)
    }

    @Test
    fun `generateScriptAndStoryboard renumbers sequel episodes and uploadLocalImageToHost validates file`() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("续集测试", DramaGenre.AI_COMIC, "奇幻冒险", "国风", "local_demo")

        val batch1 = repo.generateScriptAndStoryboard(project.id, "第一季", episodeCount = 2, shotsPerEpisode = 2)
        assertEquals(listOf(1, 2), batch1.episodes.map { it.episodeNumber })

        val batch2 = repo.generateScriptAndStoryboard(project.id, "第二季续集", episodeCount = 2, shotsPerEpisode = 2)
        assertEquals(listOf(3, 4), batch2.episodes.map { it.episodeNumber })

        val allEps = db.dramaDao().getProjectEpisodes(project.id)
        assertEquals(listOf(1, 2, 3, 4), allEps.map { it.episodeNumber })

        // Missing file rejected cleanly
        val missingRes = repo.uploadLocalImageToHost(File(testRootDir, "does_not_exist.jpg"))
        assertTrue(missingRes.isFailure)
    }

    @Test
    fun `seedIfEmpty is idempotent and recovers when theater episodes are missing`() = runTest {
        val dao = db.dramaDao()
        SeedDataFactory.seedIfEmpty(dao, "${testRootDir.absolutePath}/")
        val initialDramas = dao.countTheaterDramas()
        val initialEps = dao.countTheaterEpisodes()
        assertEquals(6, initialDramas)
        assertEquals(9, initialEps)

        // Calling again is a no-op
        SeedDataFactory.seedIfEmpty(dao, testRootDir.absolutePath)
        assertEquals(initialDramas, dao.countTheaterDramas())
        assertEquals(initialEps, dao.countTheaterEpisodes())

        // Simulate partial seed crash (dramas present, episodes missing) -> recovers cleanly
        dao.getAllTheaterEpisodes().map { it.dramaId }.distinct().forEach {
            dao.deleteTheaterEpisodesByDrama(it)
        }
        assertEquals(0, dao.countTheaterEpisodes())

        SeedDataFactory.seedIfEmpty(dao, testRootDir.absolutePath)
        assertEquals(9, dao.countTheaterEpisodes())
    }

    @Test
    fun `generateCharacterPortrait creates local portrait fallback and persists referenceImageUrl`() = runTest {
        val configStore = SecureConfigStore(context)
        configStore.saveImageConfig(ImageModelConfig())
        configStore.saveImageHostConfig(ImageHostConfig())
        val repo = buildRepository(configStore = configStore)
        val project = repo.createProject("定妆照测试剧", DramaGenre.CYBER_SCI_FI, "雨夜反击", "赛博电影感", "local_demo")
        val character = CharacterAsset(
            id = "char_portrait_1",
            projectId = project.id,
            name = "林渊",
            roleTag = "男主",
            appearancePrompt = "冷峻东亚青年，轮廓立体",
            wardrobePrompt = "暗黑高定风衣"
        )
        repo.saveCharacter(character)

        val res = repo.generateCharacterPortrait(character.id)
        assertTrue("Expected generateCharacterPortrait to succeed: ${res.exceptionOrNull()}", res.isSuccess)
        val updated = res.getOrThrow()
        assertTrue(updated.referenceImageUrl.isNotBlank())
        val portraitFile = File(updated.referenceImageUrl)
        assertTrue("Expected local portrait file to exist", portraitFile.exists() && portraitFile.length() > 0L)

        val persisted = db.dramaDao().getCharacters(project.id).firstOrNull { it.id == character.id }
        assertNotNull(persisted)
        assertEquals(updated.referenceImageUrl, persisted?.referenceImageUrl)

        val missingRes = repo.generateCharacterPortrait("non_existent_character")
        assertTrue(missingRes.isFailure)
    }

    @Test
    fun `generateSceneConceptArt creates local concept image fallback and persists localImagePath`() = runTest {
        val configStore = SecureConfigStore(context)
        configStore.saveImageConfig(ImageModelConfig())
        configStore.saveImageHostConfig(ImageHostConfig())
        val repo = buildRepository(configStore = configStore)
        val project = repo.createProject("概念图测试剧", DramaGenre.ANCIENT_MYSTERY, "长安夜雨", "新中式暗调", "local_demo")
        val scene = SceneAsset(
            id = "scene_concept_1",
            projectId = project.id,
            name = "雨夜朱雀大街",
            environmentPrompt = "古风青石长街，灯笼映雨",
            lightingStyle = "暖金灯笼与冷蓝雨幕对比"
        )
        repo.saveScene(scene)

        val res = repo.generateSceneConceptArt(scene.id)
        assertTrue("Expected generateSceneConceptArt to succeed: ${res.exceptionOrNull()}", res.isSuccess)
        val updated = res.getOrThrow()
        assertTrue(updated.localImagePath.isNotBlank())
        val conceptFile = File(updated.localImagePath)
        assertTrue("Expected local concept art file to exist", conceptFile.exists() && conceptFile.length() > 0L)

        val persisted = db.dramaDao().getScene(scene.id)
        assertNotNull(persisted)
        assertEquals(updated.localImagePath, persisted?.localImagePath)

        val missingRes = repo.generateSceneConceptArt("non_existent_scene")
        assertTrue(missingRes.isFailure)
    }

    @Test
    fun `exportEpisodeSrt writes srt file with fallback shot durations and rejects empty episode`() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()
        val project = repo.createProject("字幕导出测试", DramaGenre.GOD_OF_WAR, "高燃对决", "写实", "local_demo")
        val ep = Episode("ep_srt_1", project.id, 1, "第1集", "开场")
        dao.upsertEpisode(ep.toEntity())

        val shot1 = StoryboardShot(
            id = "shot_srt_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "开场特写",
            dialogue = "「三分钟后，游戏结束。」",
            durationSeconds = 4
        )
        val shot2 = StoryboardShot(
            id = "shot_srt_2",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 2,
            visualPrompt = "反派震惊",
            dialogue = "「你究竟是谁？」",
            durationSeconds = 6
        )
        repo.saveShot(shot1)
        repo.saveShot(shot2)

        val res = repo.exportEpisodeSrt(ep.id)
        assertTrue("Expected exportEpisodeSrt to succeed: ${res.exceptionOrNull()}", res.isSuccess)
        val srtFile = res.getOrThrow()
        assertEquals("Huangguo_${ep.id}.srt", srtFile.name)
        assertTrue(srtFile.exists() && srtFile.length() > 0L)
        val content = srtFile.readText()
        assertTrue(content.contains("-->"))
        assertTrue(content.contains("三分钟后，游戏结束"))
        assertTrue(content.contains("你究竟是谁"))

        val emptyRes = repo.exportEpisodeSrt("ep_without_shots")
        assertTrue(emptyRes.isFailure)
    }

    @Test
    fun `generateScriptAndStoryboard persists extracted characters and scenes with case-insensitive deduplication`() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()
        val project = repo.createProject("自动入库测试", DramaGenre.CYBER_SCI_FI, "暴雨天台逆袭", "赛博电影感", "local_demo")

        val batch1 = repo.generateScriptAndStoryboard(project.id, "暴雨天台绝地亮牌", episodeCount = 1, shotsPerEpisode = 3)
        val charsAfter1 = dao.getCharacters(project.id)
        val scenesAfter1 = dao.getScenes(project.id)

        if (batch1.characters.isNotEmpty()) {
            assertEquals(
                batch1.characters.map { it.name.trim().lowercase() }.filter { it.isNotBlank() }.distinct().size,
                charsAfter1.size
            )
        }
        if (batch1.scenes.isNotEmpty()) {
            assertEquals(
                batch1.scenes.map { it.name.trim().lowercase() }.filter { it.isNotBlank() }.distinct().size,
                scenesAfter1.size
            )
        }

        // Second generation in the same project must not create duplicate characters or scenes by trimmed case-insensitive name
        repo.generateScriptAndStoryboard(project.id, "暴雨天台绝地亮牌", episodeCount = 1, shotsPerEpisode = 3)
        val charsAfter2 = dao.getCharacters(project.id)
        val scenesAfter2 = dao.getScenes(project.id)
        assertEquals(charsAfter2.map { it.name.trim().lowercase() }.distinct().size, charsAfter2.size)
        assertEquals(scenesAfter2.map { it.name.trim().lowercase() }.distinct().size, scenesAfter2.size)

        // All shot references must point to valid persisted IDs (no dangling IDs after deduplication)
        val validCharIds = charsAfter2.map { it.id }.toSet()
        val validSceneIds = scenesAfter2.map { it.id }.toSet()
        val allShots = dao.getProjectShots(project.id).map { it.toDomain() }
        assertTrue(allShots.isNotEmpty())
        allShots.forEach { shot ->
            shot.characterIds.forEach { cid ->
                assertTrue("Shot references unknown characterId: $cid", cid in validCharIds)
            }
            if (shot.sceneId.isNotBlank()) {
                assertTrue("Shot references unknown sceneId: ${shot.sceneId}", shot.sceneId in validSceneIds)
            }
        }

        // Explicit pre-existing asset with whitespace + case difference should be reused and remapped
        if (batch1.characters.isNotEmpty() || batch1.scenes.isNotEmpty()) {
            val project2 = repo.createProject("去重映射测试", DramaGenre.CYBER_SCI_FI, "暴雨天台逆袭", "赛博电影感", "local_demo")
            val preCharName = batch1.characters.firstOrNull()?.name
            if (!preCharName.isNullOrBlank()) {
                repo.saveCharacter(
                    CharacterAsset(
                        id = "pre_char_id",
                        projectId = project2.id,
                        name = "  ${preCharName.uppercase()}  ",
                        roleTag = "预设主角",
                        appearancePrompt = "预设外貌",
                        wardrobePrompt = "预设服装"
                    )
                )
            }
            val preSceneName = batch1.scenes.firstOrNull()?.name
            if (!preSceneName.isNullOrBlank()) {
                repo.saveScene(
                    SceneAsset(
                        id = "pre_scene_id",
                        projectId = project2.id,
                        name = "  ${preSceneName.uppercase()}  ",
                        environmentPrompt = "预设场景"
                    )
                )
            }

            repo.generateScriptAndStoryboard(project2.id, "暴雨天台绝地亮牌", episodeCount = 1, shotsPerEpisode = 3)
            val p2Chars = dao.getCharacters(project2.id)
            val p2Scenes = dao.getScenes(project2.id)
            if (!preCharName.isNullOrBlank()) {
                val matchingChars = p2Chars.filter { it.name.trim().equals(preCharName.trim(), ignoreCase = true) }
                assertEquals(1, matchingChars.size)
                assertEquals("pre_char_id", matchingChars.first().id)
            }
            if (!preSceneName.isNullOrBlank()) {
                val matchingScenes = p2Scenes.filter { it.name.trim().equals(preSceneName.trim(), ignoreCase = true) }
                assertEquals(1, matchingScenes.size)
                assertEquals("pre_scene_id", matchingScenes.first().id)
            }
            val p2CharIds = p2Chars.map { it.id }.toSet()
            val p2SceneIds = p2Scenes.map { it.id }.toSet()
            dao.getProjectShots(project2.id).map { it.toDomain() }.forEach { shot ->
                shot.characterIds.forEach { cid -> assertTrue(cid in p2CharIds) }
                if (shot.sceneId.isNotBlank()) assertTrue(shot.sceneId in p2SceneIds)
            }
        }
    }

    @Test
    fun `reorderShot swaps shot indices up and down and returns false on boundaries`() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()
        val project = repo.createProject("分镜调序测试", DramaGenre.GOD_OF_WAR, "高燃反转", "写实", "local_demo")
        val ep = Episode("ep_reorder_1", project.id, 1, "第1集", "开场")
        dao.upsertEpisode(ep.toEntity())

        val s1 = StoryboardShot(id = "shot_r_1", episodeId = ep.id, projectId = project.id, shotIndex = 1, visualPrompt = "镜1", dialogue = "台词1")
        val s2 = StoryboardShot(id = "shot_r_2", episodeId = ep.id, projectId = project.id, shotIndex = 2, visualPrompt = "镜2", dialogue = "台词2")
        val s3 = StoryboardShot(id = "shot_r_3", episodeId = ep.id, projectId = project.id, shotIndex = 3, visualPrompt = "镜3", dialogue = "台词3")
        repo.saveShot(s1)
        repo.saveShot(s2)
        repo.saveShot(s3)

        // Boundary cases return false without mutating order
        assertFalse(repo.reorderShot(ep.id, s1.id, moveUp = true))
        assertFalse(repo.reorderShot(ep.id, s3.id, moveUp = false))
        assertFalse(repo.reorderShot(ep.id, "non_existent_shot", moveUp = true))
        assertEquals(listOf(s1.id, s2.id, s3.id), dao.getEpisodeShots(ep.id).map { it.id })

        // Move second shot up -> [s2, s1, s3]
        assertTrue(repo.reorderShot(ep.id, s2.id, moveUp = true))
        val afterUp = dao.getEpisodeShots(ep.id)
        assertEquals(listOf(s2.id, s1.id, s3.id), afterUp.map { it.id })
        assertEquals(listOf(1, 2, 3), afterUp.map { it.shotIndex })

        // Move s2 back down -> [s1, s2, s3]
        assertTrue(repo.reorderShot(ep.id, s2.id, moveUp = false))
        val afterDown = dao.getEpisodeShots(ep.id)
        assertEquals(listOf(s1.id, s2.id, s3.id), afterDown.map { it.id })
        assertEquals(listOf(1, 2, 3), afterDown.map { it.shotIndex })
    }

    @Test
    fun `generateBuiltInBgm writes valid RIFF WAVE file for episode`() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()
        val project = repo.createProject("内置配乐测试", DramaGenre.CYBER_SCI_FI, "赛博追击", "赛博", "local_demo")
        val ep = Episode("ep_bgm_1", project.id, 1, "第1集", "夜雨追击")
        dao.upsertEpisode(ep.toEntity())

        repo.saveShot(
            StoryboardShot(
                id = "shot_bgm_1",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "霓虹雨夜",
                dialogue = "雨夜追击",
                durationSeconds = 4
            )
        )
        repo.saveShot(
            StoryboardShot(
                id = "shot_bgm_2",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "天台对峙",
                dialogue = "到此为止",
                durationSeconds = 3
            )
        )

        val res = repo.generateBuiltInBgm(ep.id, BgmMoodPreset.TENSE_SUSPENSE)
        assertTrue("Expected generateBuiltInBgm to succeed: ${res.exceptionOrNull()}", res.isSuccess)
        val wavFile = res.getOrThrow()
        assertEquals("bgm_${ep.id}_${BgmMoodPreset.TENSE_SUSPENSE.id}.wav", wavFile.name)
        assertTrue("Expected WAV file to exist and exceed 44-byte header", wavFile.exists() && wavFile.length() > 44L)

        val header = wavFile.inputStream().use { input ->
            ByteArray(12).also { buf ->
                assertEquals(12, input.read(buf))
            }
        }
        assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(header, 8, 4, Charsets.US_ASCII))
    }

    @Test
    fun `estimateEpisodeProductionCost returns zero cost for local demo and non-empty breakdown`() = runTest {
        val configStore = SecureConfigStore(context)
        configStore.setActiveDefaultProvider(VideoProviderType.LOCAL_DEMO.id)
        configStore.saveImageConfig(ImageModelConfig())
        configStore.saveTtsConfig(TtsModelConfig())
        val repo = buildRepository(configStore = configStore)
        val dao = db.dramaDao()

        val project = repo.createProject("成本预估测试", DramaGenre.DOMINEERING_CEO, "甜宠反转", "暖光", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode("ep_cost_1", project.id, 1, "第1集", "初遇")
        dao.upsertEpisode(ep.toEntity())
        repo.saveShot(
            StoryboardShot(
                id = "shot_cost_1",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "咖啡馆特写",
                dialogue = "「好久不见。」",
                durationSeconds = 5,
                providerId = VideoProviderType.LOCAL_DEMO.id
            )
        )
        repo.saveShot(
            StoryboardShot(
                id = "shot_cost_2",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "回眸一笑",
                dialogue = "「这一次不会再放手。」",
                durationSeconds = 5,
                providerId = VideoProviderType.LOCAL_DEMO.id
            )
        )

        val estimate = repo.estimateEpisodeProductionCost(ep.id, enableAutoLipSync = false)
        assertNotNull(estimate)

        val estimateClass = estimate.javaClass
        val costMethod = estimateClass.methods.firstOrNull { m ->
            m.parameterCount == 0 &&
                Number::class.java.isAssignableFrom(
                    when (m.returnType) {
                        Double::class.javaPrimitiveType -> Double::class.javaObjectType
                        Float::class.javaPrimitiveType -> Float::class.javaObjectType
                        Int::class.javaPrimitiveType -> Int::class.javaObjectType
                        Long::class.javaPrimitiveType -> Long::class.javaObjectType
                        else -> m.returnType
                    }
                ) &&
                m.name.startsWith("get") &&
                (m.name.contains("Cost", ignoreCase = true) ||
                    m.name.contains("Yuan", ignoreCase = true) ||
                    m.name.contains("Cny", ignoreCase = true) ||
                    m.name.contains("Rmb", ignoreCase = true))
        }
        assertNotNull("Expected ProductionCostEstimate to expose a cost getter", costMethod)
        val localCost = (costMethod!!.invoke(estimate) as Number).toDouble()
        assertEquals(0.0, localCost, 0.0001)

        val breakdownMethod = estimateClass.methods.firstOrNull { m ->
            m.parameterCount == 0 &&
                m.name.startsWith("get") &&
                m.name.contains("Breakdown", ignoreCase = true)
        }
        assertNotNull("Expected ProductionCostEstimate to expose a breakdown getter", breakdownMethod)
        val breakdownValue = breakdownMethod!!.invoke(estimate)
        val breakdownNotEmpty = when (breakdownValue) {
            is Collection<*> -> breakdownValue.isNotEmpty()
            is CharSequence -> breakdownValue.isNotBlank()
            else -> false
        }
        assertTrue("Expected non-empty breakdown in ProductionCostEstimate", breakdownNotEmpty)
    }

    @Test
    fun `updateCharacterOutfitState persists trimmed outfit state and returns null for missing character`() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()
        val project = repo.createProject("服装状态测试", DramaGenre.DOMINEERING_CEO, "宴会反转", "写实", "local_demo")
        val character = CharacterAsset(
            id = "char_outfit_1",
            projectId = project.id,
            name = "苏晚",
            roleTag = "女主",
            appearancePrompt = "清冷精致五官",
            wardrobePrompt = "香槟色高定晚礼服"
        )
        repo.saveCharacter(character)

        val updated = repo.updateCharacterOutfitState(
            projectId = project.id,
            characterId = character.id,
            outfitState = "  香槟礼服裙摆沾红酒渍、右肩披黑西装  "
        )
        assertNotNull(updated)
        assertEquals("香槟礼服裙摆沾红酒渍、右肩披黑西装", updated?.outfitState)

        val persisted = dao.getCharacters(project.id).firstOrNull { it.id == character.id }?.toDomain()
        assertNotNull(persisted)
        assertEquals("香槟礼服裙摆沾红酒渍、右肩披黑西装", persisted?.outfitState)

        val missing = repo.updateCharacterOutfitState(project.id, "char_does_not_exist", "战损风衣")
        assertNull(missing)
    }

    @Test
    fun `bindCharacterVoiceReference copies audio locally persists path and rejects invalid inputs`() = runTest {
        val configStore = SecureConfigStore(context)
        configStore.saveImageHostConfig(ImageHostConfig())
        val repo = buildRepository(configStore = configStore)
        val dao = db.dramaDao()

        val project = repo.createProject("声音克隆测试", DramaGenre.GOD_OF_WAR, "雨夜亮牌", "电影感", "local_demo")
        val character = CharacterAsset(
            id = "char_voice_1",
            projectId = project.id,
            name = "陆沉",
            roleTag = "男主",
            appearancePrompt = "深邃冷峻",
            wardrobePrompt = "黑色大衣"
        )
        repo.saveCharacter(character)

        val sourceWav = File(testRootDir, "sample_voice.wav").apply {
            writeBytes("RIFF_VOICE_SAMPLE_DATA_123456".toByteArray())
        }
        val bindRes = repo.bindCharacterVoiceReference(project.id, character.id, sourceWav)
        assertTrue("Expected bindCharacterVoiceReference to succeed: ${bindRes.exceptionOrNull()}", bindRes.isSuccess)

        val updated = bindRes.getOrThrow()
        assertTrue(updated.voiceReferencePath.isNotBlank())
        assertEquals("", updated.voiceReferenceUrl)
        val copiedFile = File(updated.voiceReferencePath)
        assertTrue("Expected copied voice reference file to exist", copiedFile.exists() && copiedFile.length() > 0L)
        assertTrue(copiedFile.name.startsWith("voice_ref_${character.id}_") && copiedFile.extension == "wav")
        assertEquals(sourceWav.readText(), copiedFile.readText())

        val persisted = dao.getCharacters(project.id).firstOrNull { it.id == character.id }?.toDomain()
        assertNotNull(persisted)
        assertEquals(updated.voiceReferencePath, persisted?.voiceReferencePath)
        assertEquals("", persisted?.voiceReferenceUrl)
        val original = copiedFile.readBytes()
        sourceWav.writeText("RIFF_SECOND_VOICE")
        val replacement = repo.bindCharacterVoiceReference(project.id, character.id, sourceWav).getOrThrow()
        assertTrue(replacement.voiceReferencePath != updated.voiceReferencePath)
        assertTrue(original.contentEquals(copiedFile.readBytes()))

        // Missing file, empty file, and unknown character should fail cleanly
        val missingFileRes = repo.bindCharacterVoiceReference(project.id, character.id, File(testRootDir, "missing.wav"))
        assertTrue(missingFileRes.isFailure)

        val emptyFile = File(testRootDir, "empty.wav").apply { writeBytes(ByteArray(0)) }
        val emptyFileRes = repo.bindCharacterVoiceReference(project.id, character.id, emptyFile)
        assertTrue(emptyFileRes.isFailure)

        val missingCharRes = repo.bindCharacterVoiceReference(project.id, "char_unknown", sourceWav)
        assertTrue(missingCharRes.isFailure)
    }

    @Test
    fun `updateShotSfxAndTransition persists sfx cue and transition type with cut default`() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()
        val project = repo.createProject("音效转场测试", DramaGenre.CYBER_SCI_FI, "高能打脸", "赛博", "local_demo")
        val ep = Episode("ep_sfx_1", project.id, 1, "第1集", "对峙现场")
        dao.upsertEpisode(ep.toEntity())

        val shot = StoryboardShot(
            id = "shot_sfx_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "反派被当众甩出证据，全场哗然",
            dialogue = "「这一巴掌，是替三年前的我打的！」"
        )
        repo.saveShot(shot)

        val updated = repo.updateShotSfxAndTransition(
            shotId = shot.id,
            sfxCue = "slap",
            transitionType = "flash_white"
        )
        assertNotNull(updated)
        assertEquals("slap", updated?.sfxCue)
        assertEquals("flash_white", updated?.transitionType)

        val persisted = dao.getShot(shot.id)?.toDomain()
        assertNotNull(persisted)
        assertEquals("slap", persisted?.sfxCue)
        assertEquals("flash_white", persisted?.transitionType)

        // Blank transitionType falls back to "cut"
        val reset = repo.updateShotSfxAndTransition(shot.id, "reversal_boom", "   ")
        assertNotNull(reset)
        assertEquals("reversal_boom", reset?.sfxCue)
        assertEquals("cut", reset?.transitionType)

        val missing = repo.updateShotSfxAndTransition("shot_does_not_exist", "whoosh", "fade_black")
        assertNull(missing)
    }

    @Test
    fun `generateEpisodeCoverPoster writes non-empty png file and fails for missing episode`() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()
        val project = repo.createProject("爆款封面测试剧", DramaGenre.DOMINEERING_CEO, "豪门契约反转", "暖金高级感", "local_demo")
        val ep = Episode(
            id = "ep_cover_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集：天价婚约",
            synopsis = "雨夜签下婚约却暗藏复仇布局",
            hookEnding = "他掀开面具的那一刻，全场鸦雀无声！"
        )
        dao.upsertEpisode(ep.toEntity())
        repo.saveShot(
            StoryboardShot(
                id = "shot_cover_1",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "霓虹雨夜豪门宴会厅特写",
                dialogue = "「这场游戏，现在由我定规矩。」"
            )
        )

        val res = repo.generateEpisodeCoverPoster(ep.id)
        assertTrue("Expected generateEpisodeCoverPoster to succeed: ${res.exceptionOrNull()}", res.isSuccess)
        val posterFile = res.getOrThrow()
        assertEquals(episodeCoverFile(File(testRootDir, "exports"), project.id, ep.id, "16:9"), posterFile)
        dao.upsertEpisode(ep.copy(episodeNumber = 2).toEntity())
        assertEquals(posterFile, repo.generateEpisodeCoverPoster(ep.id).getOrThrow())
        val replacement = ep.copy(id = "ep_cover_replacement")
        dao.upsertEpisode(replacement.toEntity())
        assertNotEquals(posterFile, repo.generateEpisodeCoverPoster(replacement.id).getOrThrow())
        assertTrue("Expected non-empty PNG file", posterFile.exists() && posterFile.length() > 8L)

        val pngHeader = posterFile.inputStream().use { input ->
            ByteArray(8).also { buf -> assertEquals(8, input.read(buf)) }
        }
        val expectedPngMagic = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
        )
        assertTrue("Expected valid PNG signature", pngHeader.contentEquals(expectedPngMagic))

        assertTrue(repo.generateEpisodeCoverPoster("ep_missing_cover").isFailure)
    }

    @Test
    fun `exportJianyingDraftZip produces valid zip archive containing draft content`() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()
        val project = repo.createProject("剪映导出压缩测试", DramaGenre.ANCIENT_MYSTERY, "长安迷案", "新中式", "local_demo")
        val ep = Episode("ep_jy_zip_1", project.id, 1, "第1集：雨夜惊变", "朱雀大街暗潮涌动")
        dao.upsertEpisode(ep.toEntity())

        val mockShotVideo = File(testRootDir, "mock_shot_1.mp4").apply {
            writeBytes("FAKE_MP4_STREAM_BYTES_FOR_ZIP".toByteArray())
        }
        val mockBgm = File(testRootDir, "mock_bgm.wav").apply {
            writeBytes("RIFF_FAKE_BGM_WAV_DATA".toByteArray())
        }
        repo.saveShot(
            StoryboardShot(
                id = "shot_jy_1",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "雨夜灯笼摇曳，黑衣人现身",
                dialogue = "「今夜子时，真相大白。」",
                durationSeconds = 5,
                localVideoPath = mockShotVideo.absolutePath,
                status = ShotStatus.COMPLETED
            )
        )

        val zipRes = repo.exportJianyingDraftZip(ep.id, bgmFile = mockBgm)
        assertTrue("Expected exportJianyingDraftZip to succeed: ${zipRes.exceptionOrNull()}", zipRes.isSuccess)
        val zipFile = zipRes.getOrThrow()
        assertTrue("Expected .zip file", zipFile.name.endsWith(".zip", ignoreCase = true))
        assertTrue("Expected non-empty zip file", zipFile.exists() && zipFile.length() > 0L)

        ZipFile(zipFile).use { zf ->
            val entryNames = zf.entries().toList().map { it.name }
            assertTrue("Expected zip to contain entries", entryNames.isNotEmpty())
            assertTrue(
                "Expected draft_content.json inside zip, found: $entryNames",
                entryNames.any { it.endsWith("draft_content.json") }
            )
        }

        assertTrue(repo.exportJianyingDraftZip("ep_missing_zip").isFailure)
    }

    @Test
    fun `videoGenerationCoordinator fails over from primary 429 cloud provider to backup cloud provider`() = runTest {
        val configStore = SecureConfigStore(context)
        configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                enabled = true,
                apiKey = "sk-seedance-primary",
                pollIntervalMs = 10L,
                maxPollAttempts = 2
            )
        )
        configStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.KLING,
                baseUrl = videoServer.baseUrl,
                enabled = true,
                apiKey = "sk-kling-backup",
                pollIntervalMs = 10L,
                maxPollAttempts = 2
            )
        )

        val shotsDir = File(testRootDir, "failover_shots").apply { mkdirs() }
        val backupMp4 = File(shotsDir, "kling_backup_result.mp4").apply {
            writeBytes(com.huangguo.drama.testutil.mp4HeaderFixture())
        }

        val failingPrimaryAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.SEEDANCE

            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission {
                throw AdapterException(429, "HTTP 429: Rate limit exceeded", "{\"code\":429}")
            }

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult {
                error("Should not poll failed submission")
            }

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(false, 429, "Rate limited", 10L)
        }

        val succeedingBackupAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.KLING

            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission = VideoTaskSubmission(
                taskId = "kling_failover_task_1",
                immediateVideoUrl = videoServer.serve(backupMp4)
            )

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.SUCCEEDED,
                progressPercent = 100,
                videoUrl = videoServer.serve(backupMp4)
            )

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "OK", 10L)
        }

        val registry = VideoModelAdapterRegistry(listOf(failingPrimaryAdapter, succeedingBackupAdapter))
        val coordinator = VideoGenerationCoordinator(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            httpClient = OkHttpClient(),
            shotsDir = shotsDir
        )

        val dao = db.dramaDao()
        val project = DramaProject(
            id = "proj_failover_1",
            title = "容灾测试剧",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "多模型自动切换",
            defaultProviderId = VideoProviderType.SEEDANCE.id
        )
        dao.upsertProject(project.toEntity())
        val ep = Episode("ep_failover_1", project.id, 1, "第1集", "主引擎限流")
        dao.upsertEpisode(ep.toEntity())
        val shot = StoryboardShot(
            id = "shot_failover_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "赛博雨夜特写，霓虹反射",
            dialogue = "「备用链路已接管。」",
            providerId = VideoProviderType.SEEDANCE.id
        )
        dao.upsertShot(shot.toEntity())

        // 1) With failover disabled -> fails directly with 429
        val noFailoverRes = coordinator.generateShot(shot.id, enableFailover = false)
        assertTrue(noFailoverRes.isFailure)
        assertEquals(ShotStatus.FAILED, dao.getShot(shot.id)?.toDomain()?.status)

        // Reset shot back to primary provider and trigger automatic failover
        dao.upsertShot(shot.copy(status = ShotStatus.DRAFT, errorMessage = "").toEntity())
        val failoverRes = coordinator.generateShot(shot.id, enableFailover = true)
        assertTrue("Expected failover to succeed: ${failoverRes.exceptionOrNull()}", failoverRes.isSuccess)

        val completed = failoverRes.getOrThrow()
        assertEquals(ShotStatus.COMPLETED, completed.status)
        assertEquals(VideoProviderType.KLING.id, completed.providerId)
        assertTrue(backupMp4.readBytes().contentEquals(File(completed.localVideoPath).readBytes()))

        val takes = dao.getShotTakes(shot.id).map { it.toDomain() }
        assertEquals(1, takes.size)
        assertEquals(VideoProviderType.KLING.id, takes.first().providerId)
        assertTrue(takes.first().isSelected)

        val logs = dao.observeTaskLogs().first().map { it.toDomain() }
        assertTrue("Expected FAILOVER task log", logs.any { it.shotId == shot.id && it.action == "FAILOVER" && it.success })
        assertTrue("Expected COMPLETE task log from backup provider", logs.any { it.shotId == shot.id && it.action == "COMPLETE" && it.providerName == VideoProviderType.KLING.displayName })
    }
}
