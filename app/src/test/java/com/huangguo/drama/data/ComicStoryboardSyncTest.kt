package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.comic.*
import com.huangguo.drama.data.local.*
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.domain.model.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ComicStoryboardSyncTest {
    @get:Rule val files = TemporaryFolder()
    private val panel = ComicPanel("p", 0, visualPrompt = "街角", imagePath = "raw.png", renderedPath = "lettered.png",
        characterNames = listOf("林"), bubbles = listOf(ComicSpeechBubble("a", "林", "旧", fontScale = 1.2f),
            ComicSpeechBubble("b", text = "砰", type = ComicBubbleType.SFX),
            ComicSpeechBubble("c", text = "夜", type = ComicBubbleType.NARRATION)))
    private val chapter = ComicChapter("book", "project", 1, "开篇", panels = listOf(panel),
        repairNotes = mapOf("p" to "修手"), lastReadPanelOffsetPx = 35)
    private val shot = StoryboardShot("s", "ep", "project", 1, visualPrompt = "街角", dialogue = "新\n行",
        characterIds = listOf("2"), narration = "晨")
    private val report = ComicShotReport("ep", listOf(shot), mapOf("1" to "林", "2" to "雨"))

    @Test fun independentFieldsPreserveArtAndRejectAmbiguousCast() {
        assertEquals(3, report.compare(chapter).single().differences.size)
        val edited = report.applyToComic(panel, shot, SyncField.DIALOGUE)
        assertEquals(panel.bubbles.first().copy(text = "新\n行"), edited.bubbles.first())
        assertEquals(panel.bubbles.drop(1), edited.bubbles.drop(1))
        assertEquals("raw.png", edited.imagePath)
        assertEquals("", edited.renderedPath)
        assertFalse(edited.needsRedraw)
        assertEquals("晨", report.applyToComic(edited, shot, SyncField.NARRATION).bubbles.last().text)
        assertTrue(report.applyToComic(panel, shot, SyncField.CAST).needsRedraw)
        assertEquals(shot.copy(characterIds = listOf("1")), report.applyToRoom(panel, shot, SyncField.CAST))
        assertEquals(shot.copy(narration = "夜"), report.applyToRoom(panel, shot, SyncField.NARRATION))
        assertEquals(shot.copy(dialogue = "旧"), report.applyToRoom(panel, shot, SyncField.DIALOGUE))
        val ambiguous = report.copy(names = mapOf("1" to "林", "2" to "林"))
        assertThrows(IllegalStateException::class.java) { ambiguous.applyToRoom(panel, shot, SyncField.CAST) }
        assertThrows(IllegalStateException::class.java) { ambiguous.applyToComic(panel, shot, SyncField.CAST) }
        assertNull(report.compare(chapter.copy(subEpisodeIndex = 1)).single().shot)
        assertFalse(report.copy(shots = emptyList()).compare(chapter).single().affected)
    }

    @Test fun linkSurvivesMetadataSavesRemovalUndoAndExplicitUnlink() {
        val store = ComicBookStore(files.root)
        val original = store.saveChapter(chapter.copy(panels = listOf(panel, panel.copy(id = "q", panelIndex = 1))))
        val linked = store.bindStoryboardShot(original, "p", "s")
        assertEquals(original.copy(shotLinks = mapOf("p" to "s")), linked)
        assertEquals(linked, store.saveChapter(original))
        assertThrows(IllegalStateException::class.java) { store.bindStoryboardShot(original, "q", "other") }
        assertThrows(IllegalArgumentException::class.java) { store.bindStoryboardShot(linked, "q", "s") }
        val deleted = store.deletePanel("project", "book", "p", linked)!!
        assertTrue(deleted.shotLinks.isEmpty())
        val restored = store.undoChapter("project", "book", deleted)!!
        assertEquals(linked.shotLinks, restored.shotLinks)
        val unbound = store.bindStoryboardShot(restored, "p", null)
        assertTrue(unbound.shotLinks.isEmpty())
        assertThrows(IllegalStateException::class.java) { store.applyStoryboardPanel(restored, panel) }
    }

    @Test fun realRoomDetectsEditsAndRejectsStaleConfirmationsInBothDirections() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.dramaDao()
            val client = OkHttpClient.Builder().addInterceptor { error("unexpected network") }.build()
            val repo = DramaRepository(dao, SecureConfigStore(context), LlmScriptGenerator(HttpAdapterSupport(client)),
                files.newFolder("exports"), roomDatabase = db)
            val pid = repo.createProject("同步", DramaGenre.NOVEL_GENERAL, "", "", "").id
            dao.upsertEpisode(Episode("ep", pid, 1, "开篇", "").toEntity())
            dao.upsertCharacter(CharacterAsset("2", pid, "雨", "", "", "").toEntity())
            val initial = shot.copy(projectId = pid)
            dao.upsertShot(initial.toEntity())
            val saved = repo.comicBookStore.saveChapter(chapter.copy(projectId = pid))
            val flow = repo.observeComicShots(saved)
            val before = withTimeout(10000) { flow.first() }
            fun request(direction: SyncDirection, field: SyncField? = null) = SyncRequest("p", "s", direction, field)
            val bound = repo.syncComicShot(saved, before, request(SyncDirection.BIND))
            dao.upsertShot(initial.copy(dialogue = "更新", shotIndex = 3).toEntity())
            val current = withTimeout(10000) { flow.first { it.shots.firstOrNull()?.dialogue == "更新" } }
            assertTrue(current.compare(bound).single().affected)
            val pull = request(SyncDirection.TO_COMIC, SyncField.DIALOGUE)
            assertTrue(runCatching { repo.syncComicShot(bound, before, pull) }.isFailure)
            val updated = repo.syncComicShot(bound, current, pull)
            assertEquals("更新", updated.panels.single().bubbles.first().text)
            val push = request(SyncDirection.TO_ROOM, SyncField.NARRATION)
            assertTrue(runCatching { repo.syncComicShot(bound, current, push) }.isFailure)
            repo.syncComicShot(updated, current, push)
            assertEquals("夜", dao.getShot("s")!!.toDomain().narration)
            assertEquals("更新", dao.getShot("s")!!.toDomain().dialogue)
            assertTrue(repo.syncComicShot(updated, current, request(SyncDirection.UNBIND)).shotLinks.isEmpty())
        } finally { db.close() }
    }
}
