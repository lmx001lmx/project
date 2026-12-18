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
                .addMigrations(DramaDatabase.MIGRATION_7_8).build()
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
}
