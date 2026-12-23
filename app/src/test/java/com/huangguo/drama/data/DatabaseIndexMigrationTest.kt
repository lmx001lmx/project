package com.huangguo.drama.data

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.CharacterAssetEntity
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.DramaProjectEntity
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.SceneAssetEntity
import com.huangguo.drama.data.local.StoryboardShotEntity
import com.huangguo.drama.data.local.TaskLogEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DatabaseIndexMigrationTest {
    @Test
    fun `version seven upgrade retains every table and adds query indexes`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "index-migration-${UUID.randomUUID()}.db"
        val project = DramaProjectEntity("project", "漫画", "AI_COMIC", "", "", "1:1", "", 0L, 0L, 100L)
        val character = CharacterAssetEntity("character", project.id, "角色", "", "", "", "", 0L)
        val scene = SceneAssetEntity("scene", project.id, "场景", "", "", "", "")
        val episode = EpisodeEntity("episode", project.id, 1, "第一话", "", "", "chapter.cbz", 99L)
        val shot = StoryboardShotEntity(
            "shot", episode.id, project.id, 1, "MEDIUM", "[]", "画面", "对白", "", "", "",
            "FAILED", 0, "", "可重试", 100L, sceneId = scene.id
        )
        var db: DramaDatabase? = null
        try {
            db = Room.databaseBuilder(context, DramaDatabase::class.java, name).build()
            val dao = db.dramaDao()
            dao.upsertProject(project)
            dao.upsertCharacter(character)
            dao.upsertScene(scene)
            dao.upsertEpisode(episode)
            dao.upsertShot(shot)
            dao.insertTaskLog(TaskLogEntity("log", 100L, "provider", shot.id, "generate", 503, false, "retry", ""))
            db.close()
            db = null
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { legacy ->
                val indexes = mutableListOf<String>()
                legacy.rawQuery("SELECT name FROM sqlite_master WHERE type = 'index' AND name LIKE 'index_%'", null).use { cursor ->
                    while (cursor.moveToNext()) indexes += cursor.getString(0)
                }
                indexes.forEach { legacy.execSQL("DROP INDEX `$it`") }
                legacy.version = 7
            }
            db = Room.databaseBuilder(context, DramaDatabase::class.java, name)
                .addMigrations(DramaDatabase.MIGRATION_7_8, DramaDatabase.MIGRATION_8_9).build()
            val upgraded = db.dramaDao()
            assertEquals(project, upgraded.getProject(project.id))
            assertEquals(character, upgraded.getCharacter(character.id))
            assertEquals(scene, upgraded.getScene(scene.id))
            assertEquals(episode, upgraded.getEpisode(episode.id))
            assertEquals(shot, upgraded.getShot(shot.id))
            val sqlite = db.openHelper.writableDatabase
            sqlite.query("SELECT COUNT(*) FROM task_logs WHERE id = 'log' AND success = 0").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
            sqlite.query("SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name LIKE 'index_%'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(9, cursor.getInt(0))
            }
            sqlite.query("EXPLAIN QUERY PLAN SELECT * FROM storyboard_shots WHERE episodeId = 'episode' ORDER BY shotIndex").use { cursor ->
                val details = mutableListOf<String>()
                while (cursor.moveToNext()) details += cursor.getString(3)
                assertTrue(details.joinToString().contains("index_storyboard_shots_episodeId_shotIndex"))
            }
        } finally {
            db?.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun `version eight upgrade adds character aliases and roleTier with safe defaults`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "char-alias-migration-${UUID.randomUUID()}.db"
        var db: DramaDatabase? = null
        try {
            SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { legacy ->
                legacy.execSQL(
                    "CREATE TABLE IF NOT EXISTS `drama_projects` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `genreName` TEXT NOT NULL, `logline` TEXT NOT NULL, `visualStyle` TEXT NOT NULL, `aspectRatio` TEXT NOT NULL, `defaultProviderId` TEXT NOT NULL, `coverColorStart` INTEGER NOT NULL, `coverColorEnd` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `storyBibleNotes` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                legacy.execSQL(
                    "CREATE TABLE IF NOT EXISTS `character_assets` (`id` TEXT NOT NULL, `projectId` TEXT NOT NULL, `name` TEXT NOT NULL, `roleTag` TEXT NOT NULL, `appearancePrompt` TEXT NOT NULL, `wardrobePrompt` TEXT NOT NULL, `referenceImageUrl` TEXT NOT NULL, `accentColor` INTEGER NOT NULL, `outfitState` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                legacy.execSQL("CREATE INDEX IF NOT EXISTS `index_character_assets_projectId` ON `character_assets` (`projectId`)")
                legacy.execSQL(
                    "CREATE TABLE IF NOT EXISTS `scene_assets` (`id` TEXT NOT NULL, `projectId` TEXT NOT NULL, `name` TEXT NOT NULL, `environmentPrompt` TEXT NOT NULL, `lightingStyle` TEXT NOT NULL, `referenceImageUrl` TEXT NOT NULL, `localImagePath` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                legacy.execSQL("CREATE INDEX IF NOT EXISTS `index_scene_assets_projectId` ON `scene_assets` (`projectId`)")
                legacy.execSQL(
                    "CREATE TABLE IF NOT EXISTS `episodes` (`id` TEXT NOT NULL, `projectId` TEXT NOT NULL, `episodeNumber` INTEGER NOT NULL, `title` TEXT NOT NULL, `synopsis` TEXT NOT NULL, `hookEnding` TEXT NOT NULL, `exportedComicPath` TEXT NOT NULL, `exportedAt` INTEGER NOT NULL, `storyMemorySummary` TEXT NOT NULL, `sourceNovelText` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                legacy.execSQL("CREATE INDEX IF NOT EXISTS `index_episodes_projectId_episodeNumber` ON `episodes` (`projectId`, `episodeNumber`)")
                legacy.execSQL(
                    "CREATE TABLE IF NOT EXISTS `storyboard_shots` (`id` TEXT NOT NULL, `episodeId` TEXT NOT NULL, `projectId` TEXT NOT NULL, `shotIndex` INTEGER NOT NULL, `scaleName` TEXT NOT NULL, `characterIdsJson` TEXT NOT NULL, `visualPrompt` TEXT NOT NULL, `dialogue` TEXT NOT NULL, `emotionMood` TEXT NOT NULL, `providerId` TEXT NOT NULL, `modelName` TEXT NOT NULL, `statusName` TEXT NOT NULL, `progressPercent` INTEGER NOT NULL, `remoteTaskId` TEXT NOT NULL, `errorMessage` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `sceneId` TEXT NOT NULL, `keyframeLocalPath` TEXT NOT NULL, `remotePollEndpoint` TEXT NOT NULL, `narration` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                legacy.execSQL("CREATE INDEX IF NOT EXISTS `index_storyboard_shots_projectId_shotIndex` ON `storyboard_shots` (`projectId`, `shotIndex`)")
                legacy.execSQL("CREATE INDEX IF NOT EXISTS `index_storyboard_shots_episodeId_shotIndex` ON `storyboard_shots` (`episodeId`, `shotIndex`)")
                legacy.execSQL("CREATE INDEX IF NOT EXISTS `index_storyboard_shots_sceneId` ON `storyboard_shots` (`sceneId`)")
                legacy.execSQL(
                    "CREATE TABLE IF NOT EXISTS `task_logs` (`id` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, `providerName` TEXT NOT NULL, `shotId` TEXT NOT NULL, `action` TEXT NOT NULL, `httpCode` INTEGER NOT NULL, `success` INTEGER NOT NULL, `message` TEXT NOT NULL, `rawSnippet` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                legacy.execSQL("CREATE INDEX IF NOT EXISTS `index_task_logs_timestamp` ON `task_logs` (`timestamp`)")
                legacy.execSQL("CREATE INDEX IF NOT EXISTS `index_task_logs_shotId` ON `task_logs` (`shotId`)")
                legacy.execSQL("CREATE INDEX IF NOT EXISTS `index_drama_projects_updatedAt` ON `drama_projects` (`updatedAt`)")
                legacy.execSQL("INSERT INTO `drama_projects` VALUES ('p1', '测试', 'AI_COMIC', '', '', '3:4', '', 0, 0, 100, '')")
                legacy.execSQL("INSERT INTO `character_assets` VALUES ('c1', 'p1', '沈砚', '男主', '黑发', '玄衣', '', 0, '')")
                legacy.version = 8
            }
            db = Room.databaseBuilder(context, DramaDatabase::class.java, name)
                .addMigrations(DramaDatabase.MIGRATION_8_9).build()
            val upgraded = db.dramaDao().getCharacter("c1")
            assertEquals("沈砚", upgraded?.name)
            assertEquals("[]", upgraded?.aliasesJson)
            assertEquals("SUPPORTING", upgraded?.roleTier)
        } finally {
            db?.close()
            context.deleteDatabase(name)
        }
    }
}
