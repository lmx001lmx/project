package com.huangguo.drama.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SceneAssetEntity
import com.huangguo.drama.data.local.SecretCipher
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.SeedDataFactory
import com.huangguo.drama.data.local.ShotTakeEntity
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.LocalDemoVideoAdapter
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DatabaseMigrationAndIntegrityTest {

    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File
    private val createdDbNames = mutableListOf<String>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = File(context.cacheDir, "migration_integrity_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        db.close()
        createdDbNames.forEach { context.deleteDatabase(it) }
        createdDbNames.clear()
        testRootDir.deleteRecursively()
    }

    private fun newDbName(prefix: String): String {
        val name = "${prefix}_${UUID.randomUUID().toString().take(8)}.db"
        context.deleteDatabase(name)
        createdDbNames.add(name)
        return name
    }

    private fun buildRepository(
        database: DramaDatabase = db,
        configStore: SecureConfigStore = SecureConfigStore(context),
        customAdapter: VideoModelAdapter? = null
    ): DramaRepository {
        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val theaterCacheDir = File(testRootDir, "theater_cache").apply { mkdirs() }
        val exportsDir = File(testRootDir, "exports").apply { mkdirs() }
        val keyframesDir = File(testRootDir, "keyframes").apply { mkdirs() }
        val audioDir = File(testRootDir, "audio").apply { mkdirs() }
        val okHttpClient = OkHttpClient()
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val synthesizer = LocalDramaVideoSynthesizer()
        val registry = VideoModelAdapterRegistry(
            listOf(customAdapter ?: LocalDemoVideoAdapter(synthesizer, shotsDir))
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
            keyframesDir = keyframesDir,
            audioDir = audioDir
        )
    }

    private fun tableColumns(database: DramaDatabase, tableName: String): Set<String> {
        val columns = mutableSetOf<String>()
        database.openHelper.readableDatabase.query("PRAGMA table_info(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) {
                    columns.add(cursor.getString(nameIdx))
                }
            }
        }
        return columns
    }

    // -------------------------------------------------------------------------
    // 1. Real SQLite v1 / v2 / v3 -> v4 Migration Regression Tests
    // -------------------------------------------------------------------------

    @Test
    fun `real sqlite v1 migrates through v2 v3 to v4 preserving all data and adding defaults`() = runTest {
        assertEquals(1, DramaDatabase.MIGRATION_1_2.startVersion)
        assertEquals(2, DramaDatabase.MIGRATION_1_2.endVersion)
        assertEquals(2, DramaDatabase.MIGRATION_2_3.startVersion)
        assertEquals(3, DramaDatabase.MIGRATION_2_3.endVersion)
        assertEquals(3, DramaDatabase.MIGRATION_3_4.startVersion)
        assertEquals(4, DramaDatabase.MIGRATION_3_4.endVersion)

        val dbName = newDbName("mig_v1_to_v4")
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
                    "INSERT INTO drama_projects VALUES ('p_v1','v1老剧','GOD_OF_WAR','旧简介','冷青暖金','9:16','local_demo',10,20,1,1001)"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO character_assets VALUES ('c_v1','p_v1','林渊','男主','冷峻','风衣','https://img/c1.jpg','低沉',99)"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO episodes VALUES ('e_v1','p_v1',1,'第1集','概要','悬念结尾','/tmp/v1.mp4',2002)"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO storyboard_shots VALUES ('s_v1','e_v1','p_v1',1,'CU','PUSH_IN','[\"c_v1\"]','雨夜特写','台词v1','紧张',5,'','','local_demo','demo-v1','COMPLETED',100,'task1','','/tmp/s1.mp4','',3003)"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO watch_history VALUES ('drama_v1',2,4004)"
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        v1Helper.writableDatabase.close()
        v1Helper.close()

        val migrated = Room.databaseBuilder(context, DramaDatabase::class.java, dbName)
            .addMigrations(
                DramaDatabase.MIGRATION_1_2,
                DramaDatabase.MIGRATION_2_3,
                DramaDatabase.MIGRATION_3_4,
                DramaDatabase.MIGRATION_4_5
            )
            .allowMainThreadQueries()
            .build()

        try {
            val dao = migrated.dramaDao()

            // Verify all migrated columns exist
            val charCols = tableColumns(migrated, "character_assets")
            assertTrue(charCols.containsAll(listOf("voiceId", "voiceReferencePath", "voiceReferenceUrl", "outfitState")))
            val epCols = tableColumns(migrated, "episodes")
            assertTrue(epCols.containsAll(listOf("bgmStyle", "burnSubtitles", "storyMemorySummary", "subtitleStyleId")))
            val shotCols = tableColumns(migrated, "storyboard_shots")
            assertTrue(
                shotCols.containsAll(
                    listOf(
                        "sceneId", "keyframeLocalPath", "localAudioPath", "audioDurationMs",
                        "lipSyncedVideoPath", "remotePollEndpoint", "sfxCue", "transitionType",
                        "trimStartMs", "trimEndMs", "audioOffsetMs"
                    )
                )
            )
            assertTrue(tableColumns(migrated, "scene_assets").containsAll(listOf("id", "projectId", "localImagePath")))
            assertTrue(tableColumns(migrated, "shot_takes").containsAll(listOf("id", "shotId", "isSelected")))

            // Verify existing v1 data preserved losslessly with expected defaults
            val proj = dao.getProject("p_v1")?.toDomain()
            assertNotNull(proj)
            assertEquals("v1老剧", proj?.title)
            assertTrue(proj?.isPublishedToTheater == true)

            val char = dao.getCharacter("c_v1")?.toDomain()
            assertNotNull(char)
            assertEquals("林渊", char?.name)
            assertEquals("zh_male_calm", char?.voiceId)
            assertEquals("", char?.voiceReferencePath)
            assertEquals("", char?.voiceReferenceUrl)
            assertEquals("", char?.outfitState)

            val ep = dao.getEpisode("e_v1")?.toDomain()
            assertNotNull(ep)
            assertEquals("第1集", ep?.title)
            assertEquals("/tmp/v1.mp4", ep?.exportedVideoPath)
            assertEquals("悬疑燃向", ep?.bgmStyle)
            assertTrue(ep?.burnSubtitles == true)
            assertEquals("", ep?.storyMemorySummary)
            assertEquals(SubtitleStylePreset.HONGGUO_GOLD.id, ep?.subtitleStyleId)

            val shot = dao.getShot("s_v1")?.toDomain()
            assertNotNull(shot)
            assertEquals("台词v1", shot?.dialogue)
            assertEquals(listOf("c_v1"), shot?.characterIds)
            assertEquals("", shot?.sceneId)
            assertEquals(0L, shot?.audioDurationMs)
            assertEquals("", shot?.sfxCue)
            assertEquals("cut", shot?.transitionType)
            assertEquals(0L, shot?.trimStartMs)
            assertEquals(0L, shot?.trimEndMs)
            assertEquals(0L, shot?.audioOffsetMs)

            // New v2 tables are writable
            dao.upsertScene(SceneAssetEntity("sc_new", "p_v1", "雨夜街头", "霓虹", "冷青", "", ""))
            dao.upsertShotTake(ShotTakeEntity("tk_new", "s_v1", "p_v1", "local_demo", "v1", "", "/tmp/tk.mp4", true, 5005L, ""))
            assertEquals(1, dao.getScenes("p_v1").size)
            assertEquals(1, dao.getShotTakes("s_v1").size)
        } finally {
            migrated.close()
        }
    }

    @Test
    fun `real sqlite v2 migrates through v3 to v4 preserving v2 fields and applying v3 v4 defaults`() = runTest {
        val dbName = newDbName("mig_v2_to_v4")
        val v2Helper = object : SQLiteOpenHelper(context, dbName, null, 2) {
            override fun onCreate(sqLiteDb: SQLiteDatabase) {
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `drama_projects` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `genreName` TEXT NOT NULL, `logline` TEXT NOT NULL, `visualStyle` TEXT NOT NULL, `aspectRatio` TEXT NOT NULL, `defaultProviderId` TEXT NOT NULL, `coverColorStart` INTEGER NOT NULL, `coverColorEnd` INTEGER NOT NULL, `isPublishedToTheater` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `character_assets` (`id` TEXT NOT NULL, `projectId` TEXT NOT NULL, `name` TEXT NOT NULL, `roleTag` TEXT NOT NULL, `appearancePrompt` TEXT NOT NULL, `wardrobePrompt` TEXT NOT NULL, `referenceImageUrl` TEXT NOT NULL, `voiceStyle` TEXT NOT NULL, `accentColor` INTEGER NOT NULL, `voiceId` TEXT NOT NULL DEFAULT 'zh_male_calm', PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `scene_assets` (`id` TEXT NOT NULL, `projectId` TEXT NOT NULL, `name` TEXT NOT NULL, `environmentPrompt` TEXT NOT NULL, `lightingStyle` TEXT NOT NULL, `referenceImageUrl` TEXT NOT NULL, `localImagePath` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `shot_takes` (`id` TEXT NOT NULL, `shotId` TEXT NOT NULL, `projectId` TEXT NOT NULL, `providerId` TEXT NOT NULL, `modelName` TEXT NOT NULL, `remoteVideoUrl` TEXT NOT NULL, `localVideoPath` TEXT NOT NULL, `isSelected` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `note` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `episodes` (`id` TEXT NOT NULL, `projectId` TEXT NOT NULL, `episodeNumber` INTEGER NOT NULL, `title` TEXT NOT NULL, `synopsis` TEXT NOT NULL, `hookEnding` TEXT NOT NULL, `exportedVideoPath` TEXT NOT NULL, `exportedAt` INTEGER NOT NULL, `bgmStyle` TEXT NOT NULL DEFAULT '悬疑燃向', `burnSubtitles` INTEGER NOT NULL DEFAULT 1, `storyMemorySummary` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `storyboard_shots` (`id` TEXT NOT NULL, `episodeId` TEXT NOT NULL, `projectId` TEXT NOT NULL, `shotIndex` INTEGER NOT NULL, `scaleName` TEXT NOT NULL, `cameraMovementName` TEXT NOT NULL, `characterIdsJson` TEXT NOT NULL, `visualPrompt` TEXT NOT NULL, `dialogue` TEXT NOT NULL, `emotionMood` TEXT NOT NULL, `durationSeconds` INTEGER NOT NULL, `firstFrameUrl` TEXT NOT NULL, `lastFrameUrl` TEXT NOT NULL, `providerId` TEXT NOT NULL, `modelName` TEXT NOT NULL, `statusName` TEXT NOT NULL, `progressPercent` INTEGER NOT NULL, `remoteTaskId` TEXT NOT NULL, `remoteVideoUrl` TEXT NOT NULL, `localVideoPath` TEXT NOT NULL, `errorMessage` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `sceneId` TEXT NOT NULL DEFAULT '', `keyframeLocalPath` TEXT NOT NULL DEFAULT '', `localAudioPath` TEXT NOT NULL DEFAULT '', `audioDurationMs` INTEGER NOT NULL DEFAULT 0, `lipSyncedVideoPath` TEXT NOT NULL DEFAULT '', `remotePollEndpoint` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`id`))"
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
                    "INSERT INTO drama_projects VALUES ('p_v2','v2短剧','ANCIENT_MYSTERY','长安谜案','古风','9:16','local_demo',1,2,0,2000)"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO character_assets VALUES ('c_v2','p_v2','顾倾城','女主','高冷','长裙','','清冷',2,'zh_female_cold')"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO scene_assets VALUES ('sc_v2','p_v2','朱雀大街','古风夜雨','暖金灯笼','','/tmp/sc_v2.png')"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO episodes VALUES ('e_v2','p_v2',2,'第2集','夜探','红轿停门','',0,'古风悬疑',0,'前情提要v2')"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO storyboard_shots VALUES ('s_v2','e_v2','p_v2',1,'WS','ORBIT','[\"c_v2\"]','长街雨幕','台词v2','悬疑',6,'','','local_demo','','COMPLETED',100,'','','/tmp/s_v2.mp4','',2500,'sc_v2','/tmp/kf_v2.png','/tmp/aud_v2.wav',4200,'','')"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO shot_takes VALUES ('tk_v2','s_v2','p_v2','local_demo','v2','','/tmp/s_v2.mp4',1,2600,'最佳版本')"
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        v2Helper.writableDatabase.close()
        v2Helper.close()

        val migrated = Room.databaseBuilder(context, DramaDatabase::class.java, dbName)
            .addMigrations(DramaDatabase.MIGRATION_2_3, DramaDatabase.MIGRATION_3_4, DramaDatabase.MIGRATION_4_5)
            .allowMainThreadQueries()
            .build()

        try {
            val dao = migrated.dramaDao()
            val char = dao.getCharacter("c_v2")?.toDomain()!!
            assertEquals("zh_female_cold", char.voiceId)
            assertEquals("", char.voiceReferencePath)
            assertEquals("", char.voiceReferenceUrl)
            assertEquals("", char.outfitState)

            val ep = dao.getEpisode("e_v2")?.toDomain()!!
            assertEquals("古风悬疑", ep.bgmStyle)
            assertFalse(ep.burnSubtitles)
            assertEquals("前情提要v2", ep.storyMemorySummary)
            assertEquals("hongguo_gold", ep.subtitleStyleId)

            val shot = dao.getShot("s_v2")?.toDomain()!!
            assertEquals("sc_v2", shot.sceneId)
            assertEquals(4200L, shot.audioDurationMs)
            assertEquals("", shot.sfxCue)
            assertEquals("cut", shot.transitionType)
            assertEquals(0L, shot.trimStartMs)
            assertEquals(0L, shot.trimEndMs)
            assertEquals(0L, shot.audioOffsetMs)

            assertEquals("/tmp/sc_v2.png", dao.getScene("sc_v2")?.localImagePath)
            assertEquals(1, dao.getShotTakes("s_v2").size)
        } finally {
            migrated.close()
        }
    }

    @Test
    fun `real sqlite v3 migrates to v4 preserving v3 voice outfit sfx transition and adding v4 timeline defaults`() = runTest {
        val dbName = newDbName("mig_v3_to_v4")
        val v3Helper = object : SQLiteOpenHelper(context, dbName, null, 3) {
            override fun onCreate(sqLiteDb: SQLiteDatabase) {
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `drama_projects` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `genreName` TEXT NOT NULL, `logline` TEXT NOT NULL, `visualStyle` TEXT NOT NULL, `aspectRatio` TEXT NOT NULL, `defaultProviderId` TEXT NOT NULL, `coverColorStart` INTEGER NOT NULL, `coverColorEnd` INTEGER NOT NULL, `isPublishedToTheater` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `character_assets` (`id` TEXT NOT NULL, `projectId` TEXT NOT NULL, `name` TEXT NOT NULL, `roleTag` TEXT NOT NULL, `appearancePrompt` TEXT NOT NULL, `wardrobePrompt` TEXT NOT NULL, `referenceImageUrl` TEXT NOT NULL, `voiceStyle` TEXT NOT NULL, `accentColor` INTEGER NOT NULL, `voiceId` TEXT NOT NULL DEFAULT 'zh_male_calm', `voiceReferencePath` TEXT NOT NULL DEFAULT '', `voiceReferenceUrl` TEXT NOT NULL DEFAULT '', `outfitState` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `scene_assets` (`id` TEXT NOT NULL, `projectId` TEXT NOT NULL, `name` TEXT NOT NULL, `environmentPrompt` TEXT NOT NULL, `lightingStyle` TEXT NOT NULL, `referenceImageUrl` TEXT NOT NULL, `localImagePath` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `shot_takes` (`id` TEXT NOT NULL, `shotId` TEXT NOT NULL, `projectId` TEXT NOT NULL, `providerId` TEXT NOT NULL, `modelName` TEXT NOT NULL, `remoteVideoUrl` TEXT NOT NULL, `localVideoPath` TEXT NOT NULL, `isSelected` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `note` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `episodes` (`id` TEXT NOT NULL, `projectId` TEXT NOT NULL, `episodeNumber` INTEGER NOT NULL, `title` TEXT NOT NULL, `synopsis` TEXT NOT NULL, `hookEnding` TEXT NOT NULL, `exportedVideoPath` TEXT NOT NULL, `exportedAt` INTEGER NOT NULL, `bgmStyle` TEXT NOT NULL DEFAULT '悬疑燃向', `burnSubtitles` INTEGER NOT NULL DEFAULT 1, `storyMemorySummary` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`id`))"
                )
                sqLiteDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `storyboard_shots` (`id` TEXT NOT NULL, `episodeId` TEXT NOT NULL, `projectId` TEXT NOT NULL, `shotIndex` INTEGER NOT NULL, `scaleName` TEXT NOT NULL, `cameraMovementName` TEXT NOT NULL, `characterIdsJson` TEXT NOT NULL, `visualPrompt` TEXT NOT NULL, `dialogue` TEXT NOT NULL, `emotionMood` TEXT NOT NULL, `durationSeconds` INTEGER NOT NULL, `firstFrameUrl` TEXT NOT NULL, `lastFrameUrl` TEXT NOT NULL, `providerId` TEXT NOT NULL, `modelName` TEXT NOT NULL, `statusName` TEXT NOT NULL, `progressPercent` INTEGER NOT NULL, `remoteTaskId` TEXT NOT NULL, `remoteVideoUrl` TEXT NOT NULL, `localVideoPath` TEXT NOT NULL, `errorMessage` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `sceneId` TEXT NOT NULL DEFAULT '', `keyframeLocalPath` TEXT NOT NULL DEFAULT '', `localAudioPath` TEXT NOT NULL DEFAULT '', `audioDurationMs` INTEGER NOT NULL DEFAULT 0, `lipSyncedVideoPath` TEXT NOT NULL DEFAULT '', `remotePollEndpoint` TEXT NOT NULL DEFAULT '', `sfxCue` TEXT NOT NULL DEFAULT '', `transitionType` TEXT NOT NULL DEFAULT 'cut', PRIMARY KEY(`id`))"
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
                    "INSERT INTO drama_projects VALUES ('p_v3','v3短剧','CYBER_SCI_FI','末世方舟','赛博','9:16','local_demo',1,2,0,3000)"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO character_assets VALUES ('c_v3','p_v3','陆沉','男主','冷酷','风衣','','低沉',3,'zh_male_calm','/tmp/ref.wav','https://cdn/ref.wav','战损风衣')"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO episodes VALUES ('e_v3','p_v3',3,'第3集','反击','悬念','',0,'燃向',1,'记忆v3')"
                )
                sqLiteDb.execSQL(
                    "INSERT INTO storyboard_shots VALUES ('s_v3','e_v3','p_v3',1,'ECU','PAN_UP','[\"c_v3\"]','电闪雷鸣','台词v3','高燃',5,'','','local_demo','','DRAFT',0,'','','','',3100,'','','',0,'','','thunder_boom','flash_white')"
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        v3Helper.writableDatabase.close()
        v3Helper.close()

        val migrated = Room.databaseBuilder(context, DramaDatabase::class.java, dbName)
            .addMigrations(DramaDatabase.MIGRATION_3_4, DramaDatabase.MIGRATION_4_5)
            .allowMainThreadQueries()
            .build()

        try {
            val dao = migrated.dramaDao()
            val char = dao.getCharacter("c_v3")?.toDomain()!!
            assertEquals("/tmp/ref.wav", char.voiceReferencePath)
            assertEquals("https://cdn/ref.wav", char.voiceReferenceUrl)
            assertEquals("战损风衣", char.outfitState)

            val ep = dao.getEpisode("e_v3")?.toDomain()!!
            assertEquals("hongguo_gold", ep.subtitleStyleId)

            val shot = dao.getShot("s_v3")?.toDomain()!!
            assertEquals("thunder_boom", shot.sfxCue)
            assertEquals("flash_white", shot.transitionType)
            assertEquals(0L, shot.trimStartMs)
            assertEquals(0L, shot.trimEndMs)
            assertEquals(0L, shot.audioOffsetMs)

            // Verify v4 fields can be mutated and persisted cleanly
            dao.upsertEpisode(ep.copy(subtitleStyleId = SubtitleStylePreset.SUSPENSE_RED.id).toEntity())
            dao.upsertShot(shot.copy(trimStartMs = 300L, trimEndMs = 4500L, audioOffsetMs = -120L).toEntity())
            assertEquals(SubtitleStylePreset.SUSPENSE_RED.id, dao.getEpisode("e_v3")?.subtitleStyleId)
            val updatedShot = dao.getShot("s_v3")!!
            assertEquals(300L, updatedShot.trimStartMs)
            assertEquals(4500L, updatedShot.trimEndMs)
            assertEquals(-120L, updatedShot.audioOffsetMs)
        } finally {
            migrated.close()
        }
    }

    // -------------------------------------------------------------------------
    // 2. SecureConfigStore Round-Trip, Corruption Fallback & Concurrency
    // -------------------------------------------------------------------------

    @Test
    fun `secure config store round-trips configs handles whitespace corrupted payloads and concurrent writes`() = runTest {
        val store = SecureConfigStore(context)

        // Concurrent saves across multiple providers & config types
        val writes = listOf(
            async {
                store.saveProviderConfig(
                    VideoModelConfig(providerType = VideoProviderType.SEEDANCE, apiKey = "sk-seed-01", defaultDuration = 8)
                )
            },
            async {
                store.saveProviderConfig(
                    VideoModelConfig(providerType = VideoProviderType.KLING, apiKey = "sk-kling-02", secondaryKey = "sec-02")
                )
            },
            async {
                store.saveProviderConfig(
                    VideoModelConfig(providerType = VideoProviderType.RUNWAY, apiKey = "sk-runway-03")
                )
            },
            async {
                store.saveLlmConfig(LlmModelConfig(apiKey = "sk-llm-99", modelName = "deepseek-reasoner"))
            },
            async {
                store.saveImageConfig(ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT, apiKey = "sk-img-99"))
            },
            async {
                store.saveTtsConfig(TtsModelConfig(providerType = TtsProviderType.FISH_SPEECH, apiKey = "sk-tts-99"))
            },
            async {
                store.saveLipSyncConfig(LipSyncModelConfig(providerType = LipSyncProviderType.FAL_LATENTSYNC, apiKey = "sk-lip-99"))
            },
            async {
                store.saveImageHostConfig(ImageHostConfig(mode = ImageHostMode.LITTERBOX_FREE, uploadUrl = "https://litterbox.catbox.moe/resources/internals/api.php"))
            }
        )
        writes.awaitAll()

        // Verify all concurrent writes survived without lost updates
        assertEquals("sk-seed-01", store.getProviderConfig("  seedance  ").apiKey)
        assertEquals(8, store.getProviderConfig(VideoProviderType.SEEDANCE.id).defaultDuration)
        assertEquals("sk-kling-02", store.getProviderConfig(VideoProviderType.KLING.id).apiKey)
        assertEquals("sec-02", store.getProviderConfig(VideoProviderType.KLING.id).secondaryKey)
        assertEquals("sk-runway-03", store.getProviderConfig(VideoProviderType.RUNWAY.id).apiKey)
        assertEquals("sk-llm-99", store.getLlmConfig().apiKey)
        assertEquals(ImageProviderType.OPENAI_COMPAT, store.getImageConfig().providerType)
        assertEquals(TtsProviderType.FISH_SPEECH, store.getTtsConfig().providerType)
        assertEquals(LipSyncProviderType.FAL_LATENTSYNC, store.getLipSyncConfig().providerType)
        assertEquals(ImageHostMode.LITTERBOX_FREE, store.getImageHostConfig().mode)

        // Whitespace and blank active provider handling
        store.setActiveDefaultProvider("  kling  ")
        assertEquals(VideoProviderType.KLING.id, store.activeProviderIdFlow.first())
        store.setActiveDefaultProvider("   ")
        assertEquals(VideoProviderType.LOCAL_DEMO.id, store.activeProviderIdFlow.first())
        assertEquals(VideoProviderType.LOCAL_DEMO, store.getProviderConfig("   ").providerType)

        // Corrupted JSON and throwing cipher gracefully degrade to defaults
        val throwingCipher = object : SecretCipher {
            override fun encrypt(plainText: String): String = "corrupt"
            override fun decrypt(cipherText: String): String = throw RuntimeException("keystore broken")
        }
        val throwingStore = SecureConfigStore(context, cipher = throwingCipher)
        assertEquals(VideoProviderType.entries.size, throwingStore.getVideoConfigs().size)
        assertEquals(LlmModelConfig(), throwingStore.getLlmConfig())
        assertEquals(ImageModelConfig(), throwingStore.getImageConfig())
        assertEquals(TtsModelConfig(), throwingStore.getTtsConfig())
        assertEquals(LipSyncModelConfig(), throwingStore.getLipSyncConfig())
        assertEquals(ImageHostConfig(), throwingStore.getImageHostConfig())

        val malformedJsonCipher = object : SecretCipher {
            override fun encrypt(plainText: String): String = plainText
            override fun decrypt(cipherText: String): String = "{not_valid_json_at_all"
        }
        val malformedStore = SecureConfigStore(context, cipher = malformedJsonCipher)
        assertEquals(VideoProviderType.entries.size, malformedStore.getVideoConfigs().size)
        assertEquals(LlmModelConfig(), malformedStore.getLlmConfig())

        // Self-healing overwrite with healthy cipher restores normal reads
        val healedConfig = VideoModelConfig(providerType = VideoProviderType.HAILUO, apiKey = "sk-healed")
        store.saveProviderConfig(healedConfig)
        assertEquals("sk-healed", store.getProviderConfig(VideoProviderType.HAILUO.id).apiKey)
    }

    // -------------------------------------------------------------------------
    // 3. SeedDataFactory ID Uniqueness & Referential Integrity
    // -------------------------------------------------------------------------

    @Test
    fun `seed data factory produces unique non-blank ids valid references and safe paths`() = runTest {
        val bundle = SeedDataFactory.createSeedBundle("  ${testRootDir.absolutePath}/  ")

        // Project & characters
        assertTrue(bundle.project.id.isNotBlank())
        assertTrue(bundle.characters.isNotEmpty())
        val charIds = bundle.characters.map { it.id }
        assertTrue(charIds.all { it.isNotBlank() })
        assertEquals(charIds.size, charIds.toSet().size)
        assertTrue(bundle.characters.all { it.projectId == bundle.project.id })

        // Episodes
        assertTrue(bundle.episodes.isNotEmpty())
        val epIds = bundle.episodes.map { it.id }
        assertTrue(epIds.all { it.isNotBlank() })
        assertEquals(epIds.size, epIds.toSet().size)
        assertTrue(bundle.episodes.all { it.projectId == bundle.project.id && it.episodeNumber >= 1 })

        // Shots
        assertTrue(bundle.shots.isNotEmpty())
        val shotIds = bundle.shots.map { it.id }
        assertTrue(shotIds.all { it.isNotBlank() })
        assertEquals(shotIds.size, shotIds.toSet().size)
        val validCharIdSet = charIds.toSet()
        val validEpIdSet = epIds.toSet()
        bundle.shots.forEach { shot ->
            assertEquals(bundle.project.id, shot.projectId)
            assertTrue("Shot ${shot.id} references invalid episodeId ${shot.episodeId}", shot.episodeId in validEpIdSet)
            assertTrue("Shot ${shot.id} must have positive shotIndex", shot.shotIndex >= 1)
            assertTrue("Shot ${shot.id} must have positive duration", shot.durationSeconds >= 1)
            shot.characterIds.forEach { cid ->
                assertTrue("Shot ${shot.id} references unknown character $cid", cid in validCharIdSet)
            }
        }
        // Shot indices unique per episode
        bundle.shots.groupBy { it.episodeId }.values.forEach { epShots ->
            assertEquals(epShots.size, epShots.map { it.shotIndex }.toSet().size)
        }

        // Theater dramas & episodes
        val dramaIds = bundle.dramas.map { it.id }
        assertTrue(dramaIds.all { it.isNotBlank() })
        assertEquals(dramaIds.size, dramaIds.toSet().size)
        val validDramaIdSet = dramaIds.toSet()

        val theaterEpIds = bundle.theaterEpisodes.map { it.id }
        assertTrue(theaterEpIds.all { it.isNotBlank() })
        assertEquals(theaterEpIds.size, theaterEpIds.toSet().size)

        val allDanmakuIds = mutableListOf<String>()
        bundle.theaterEpisodes.forEach { te ->
            assertTrue("Theater episode ${te.id} references unknown drama ${te.dramaId}", te.dramaId in validDramaIdSet)
            assertTrue(te.episodeNumber >= 1)
            assertTrue(te.videoUri.startsWith(testRootDir.absolutePath + "/"))
            assertFalse("Video URI should not contain double slashes: ${te.videoUri}", te.videoUri.contains("//"))
            te.danmakuList.forEach { dm ->
                assertTrue(dm.id.isNotBlank())
                assertTrue(dm.text.isNotBlank())
                allDanmakuIds.add(dm.id)
            }
        }
        assertEquals(allDanmakuIds.size, allDanmakuIds.toSet().size)

        // Drama updatedEpisodes matches seeded theater episode count and starter sourceProjectId matches
        val epCountByDrama = bundle.theaterEpisodes.groupingBy { it.dramaId }.eachCount()
        bundle.dramas.forEach { drama ->
            assertEquals(
                "updatedEpisodes mismatch for ${drama.id}",
                epCountByDrama[drama.id] ?: 0,
                drama.updatedEpisodes
            )
            if (drama.sourceProjectId != null) {
                assertEquals(bundle.project.id, drama.sourceProjectId)
            }
        }

        // Blank cacheDirPath must not produce root-level "/file.mp4" path
        val blankPathBundle = SeedDataFactory.createSeedBundle("   ")
        assertTrue(blankPathBundle.theaterEpisodes.all { !it.videoUri.startsWith("/") && it.videoUri.endsWith(".mp4") })

        // Room seedIfEmpty idempotency
        val dao = db.dramaDao()
        SeedDataFactory.seedIfEmpty(dao, testRootDir.absolutePath)
        SeedDataFactory.seedIfEmpty(dao, testRootDir.absolutePath)
        assertEquals(bundle.dramas.size, dao.countTheaterDramas())
        assertEquals(bundle.theaterEpisodes.size, dao.countTheaterEpisodes())
    }

    // -------------------------------------------------------------------------
    // 4. DramaRepository.assembleEpisodeVideo Parameters, Errors, Cascade & Cancel
    // -------------------------------------------------------------------------

    @Test
    fun `assembleEpisodeVideo supports new grade and endcard params keeps backward compatibility and rejects invalid states`() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()

        // Blank or non-existent episode fails clearly
        val blankRes = repo.assembleEpisodeVideo(episodeId = "   ", exportToGallery = false)
        assertTrue(blankRes.isFailure)
        val missingRes = repo.assembleEpisodeVideo(episodeId = "ep_does_not_exist", exportToGallery = false)
        assertTrue(missingRes.isFailure)
        assertTrue(missingRes.exceptionOrNull()?.message.orEmpty().contains("剧集不存在"))

        // Episode with zero shots fails clearly
        val project = repo.createProject("成片参数测试剧", DramaGenre.GOD_OF_WAR, "测试", "写实", "local_demo")
        val ep = Episode(id = "ep_asm_1", projectId = project.id, episodeNumber = 1, title = "第1集", synopsis = "开场", hookEnding = "下集更精彩")
        dao.upsertEpisode(ep.toEntity())

        val emptyShotsRes = repo.assembleEpisodeVideo(
            episodeId = ep.id,
            exportToGallery = false,
            includeCliffhangerEndCard = true,
            filmColorGrade = FilmColorGrade.WARM_GOLD
        )
        assertTrue(emptyShotsRes.isFailure)
        assertTrue(emptyShotsRes.exceptionOrNull()?.message.orEmpty().contains("尚未生成任何可用分镜视频"))

        // Episode with only DRAFT shot fails clearly
        val draftShot = StoryboardShot(
            id = "shot_asm_draft",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "雨夜特写",
            dialogue = "开始",
            status = ShotStatus.DRAFT
        )
        repo.saveShot(draftShot)
        assertTrue(repo.assembleEpisodeVideo(ep.id, exportToGallery = false).isFailure)

        // Add a COMPLETED shot with a valid local file
        val clipFile = File(testRootDir, "ready_clip.mp4").apply {
            writeBytes(com.huangguo.drama.testutil.mp4HeaderFixture(256))
        }
        repo.saveShot(
            draftShot.copy(
                id = "shot_asm_ready",
                shotIndex = 2,
                status = ShotStatus.COMPLETED,
                localVideoPath = clipFile.absolutePath
            )
        )

        val partial = repo.assembleEpisodeVideo(ep.id, exportToGallery = false)
        assertTrue(partial.exceptionOrNull()?.message.orEmpty().contains("仍有 1 个分镜"))
        assertTrue(dao.getEpisode(ep.id)?.exportedVideoPath.isNullOrEmpty())
        // Use the assembler's single-clip path for the API checks. Robolectric cannot encode a Media3 timeline.
        dao.deleteShot(draftShot.id)
        assertEquals(listOf("shot_asm_ready"), dao.getEpisodeShots(ep.id).map { it.id })

        // 1) Backward-compatible call (omitting includeCliffhangerEndCard & filmColorGrade)
        val legacyRes = repo.assembleEpisodeVideo(
            episodeId = ep.id,
            exportToGallery = false,
            burnSubtitles = true
        )
        assertTrue("Expected legacy assemble call to succeed: ${legacyRes.exceptionOrNull()}", legacyRes.isSuccess)
        val legacyOutPath = legacyRes.getOrThrow()
        assertTrue(clipFile.readBytes().contentEquals(File(legacyOutPath).readBytes()))

        // 2) Call passing includeCliffhangerEndCard & filmColorGrade explicitly
        var lastProgress = 0
        val gradedRes = repo.assembleEpisodeVideo(
            episodeId = ep.id,
            exportToGallery = false,
            burnSubtitles = true,
            bgmFile = null,
            bgmVolume = Float.NaN,
            includeCliffhangerEndCard = true,
            filmColorGrade = FilmColorGrade.COLD_NOIR
        ) { progress -> lastProgress = progress }
        assertTrue("Expected graded assemble call to succeed: ${gradedRes.exceptionOrNull()}", gradedRes.isSuccess)
        val gradedOutPath = gradedRes.getOrThrow()
        assertTrue(File(gradedOutPath).exists() && File(gradedOutPath).length() > 0L)
        assertEquals(100, lastProgress)
        assertEquals(gradedOutPath, dao.getEpisode(ep.id)?.exportedVideoPath)
    }

    @Test
    fun `deleteEpisode and deleteProject cascade cleanup across db linked theater drama and local files`() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()

        // Seed starter project (which links drama_cyber_1 via sourceProjectId)
        SeedDataFactory.seedIfEmpty(dao, testRootDir.absolutePath)
        val starterId = "proj_cyber_son_in_law"
        assertNotNull(dao.getProject(starterId))
        assertNotNull(dao.getTheaterDrama("drama_cyber_1"))

        // Attach local voice & portrait files to a starter character
        val charVoice = File(testRootDir, "linyuan_voice.wav").apply { writeText("wav") }
        val charPortrait = File(testRootDir, "linyuan_portrait.png").apply { writeText("png") }
        val hero = dao.getCharacter("char_linyuan")!!.toDomain()
        repo.saveCharacter(hero.copy(voiceReferencePath = charVoice.absolutePath, referenceImageUrl = charPortrait.absolutePath))

        // Delete ep_cyber_1 only -> ep_cyber_2 must remain intact
        val ep1Video = File(testRootDir, "ep1_export.mp4").apply { writeText("mp4_ep1") }
        val shot1Video = File(testRootDir, "shot1.mp4").apply { writeText("mp4_s1") }
        val take1Video = File(testRootDir, "take1.mp4").apply { writeText("mp4_t1") }
        val ep1 = dao.getEpisode("ep_cyber_1")!!.toDomain()
        dao.upsertEpisode(ep1.copy(exportedVideoPath = ep1Video.absolutePath).toEntity())
        val shot1 = dao.getShot("shot_cyber_1_1")!!.toDomain()
        repo.saveShot(shot1.copy(localVideoPath = shot1Video.absolutePath))
        dao.upsertShotTake(
            ShotTake(
                id = "take_ep1_1",
                shotId = shot1.id,
                projectId = starterId,
                providerId = "local_demo",
                localVideoPath = take1Video.absolutePath
            ).toEntity()
        )

        repo.deleteEpisode("ep_cyber_1")
        assertNull(dao.getEpisode("ep_cyber_1"))
        assertTrue(dao.getEpisodeShots("ep_cyber_1").isEmpty())
        assertTrue(dao.getShotTakes(shot1.id).isEmpty())
        assertFalse(ep1Video.exists())
        assertFalse(shot1Video.exists())
        assertFalse(take1Video.exists())
        assertNotNull("Sibling episode must not be deleted", dao.getEpisode("ep_cyber_2"))

        // Deleting starter project must also remove sourceProjectId-linked theater drama & character files
        repo.deleteProject(starterId)
        assertNull(dao.getProject(starterId))
        assertNull(dao.getTheaterDrama("drama_cyber_1"))
        assertTrue(dao.getTheaterEpisodesByDrama("drama_cyber_1").isEmpty())
        assertFalse(charVoice.exists())
        assertFalse(charPortrait.exists())
    }

    @Test
    fun `generateAllShotsInEpisode propagates CancellationException without swallowing it`() = runTest {
        val cancellingAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.LOCAL_DEMO
            override suspend fun submitTask(config: VideoModelConfig, request: VideoGenerationRequest): VideoTaskSubmission {
                throw CancellationException("simulated coroutine cancel")
            }

            override suspend fun pollStatus(config: VideoModelConfig, submission: VideoTaskSubmission): VideoTaskStatusResult =
                VideoTaskStatusResult(submission.taskId, RemoteTaskPhase.FAILED)

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(success = true, httpCode = 200, message = "ok", latencyMs = 1L)
        }

        val repo = buildRepository(customAdapter = cancellingAdapter)
        val dao = db.dramaDao()
        val project = repo.createProject("取消传播测试", DramaGenre.CYBER_SCI_FI, "测试", "赛博", "local_demo")
        val ep = Episode("ep_cancel_1", project.id, 1, "第1集", "测试")
        dao.upsertEpisode(ep.toEntity())
        repo.saveShot(
            StoryboardShot(
                id = "shot_cancel_1",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                scale = ShotScale.CU,
                cameraMovement = CameraMovement.PUSH_IN,
                visualPrompt = "测试镜头",
                dialogue = "测试台词",
                status = ShotStatus.DRAFT
            )
        )

        var caughtCancellation = false
        try {
            repo.generateAllShotsInEpisode(ep.id)
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue("Expected CancellationException to propagate out of generateAllShotsInEpisode", caughtCancellation)
    }
}
