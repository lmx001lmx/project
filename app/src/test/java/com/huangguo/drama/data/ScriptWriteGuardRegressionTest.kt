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
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import com.huangguo.drama.work.BatchGenerationWorker
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class ScriptWriteGuardRegressionTest {
    private lateinit var db: DramaDatabase
    private lateinit var repo: DramaRepository
    private lateinit var root: File
    private val project = DramaProject("p", "原稿", DramaGenre.NOVEL_GENERAL, "梗概")
    private val chapter = Episode("a", project.id, 1, "第一章", "第一段雨落下。\n\n第二段雨停了。")
    private val shot = StoryboardShot("s", chapter.id, project.id, 1, visualPrompt = "人工调整", dialogue = "")

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        root = Files.createTempDirectory("script_write").toFile()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java).allowMainThreadQueries().build()
        val config = SecureConfigStore(context)
        val registry = VideoModelAdapterRegistry(emptyList())
        val client = OkHttpClient.Builder().addInterceptor { error("测试不允许网络调用") }.build()
        repo = DramaRepository(
            dao = db.dramaDao(), configStore = config, adapterRegistry = registry,
            coordinator = VideoGenerationCoordinator(db.dramaDao(), config, registry, client, File(root, "shots")),
            scriptGenerator = LlmScriptGenerator(HttpAdapterSupport(client)), synthesizer = LocalDramaVideoSynthesizer(),
            episodeAssembler = EpisodeVideoAssembler(context), theaterCacheDir = File(root, "theater"),
            exportsDir = File(root, "exports"), roomDatabase = db
        )
    }

    @After
    fun tearDown() {
        db.close()
        root.deleteRecursively()
    }

    @Test
    fun bibleProgressCoversTenChaptersAndReopensEditedSource() = runTest {
        repo.dao.upsertProject(project.toEntity())
        val chapters = (1..10).map { number ->
            chapter.copy(id = "chapter$number", episodeNumber = number,
                sourceNovelText = (if (number == 2) "林青说道：“跟我来。”\n" else "") + "雨".repeat(1800))
        }
        repo.dao.upsertEpisodes(chapters.map { it.toEntity() })
        repo.extractStoryBibleFromNovel(project.id).getOrThrow()
        assertEquals(listOf("林青"), repo.dao.getCharacters(project.id).map { it.name })
        assertTrue(repo.storyBibleCoverage(project.id).contains("待补齐：第7章"))
        repo.extractStoryBibleFromNovel(project.id).getOrThrow()
        assertTrue(repo.storyBibleCoverage(project.id).contains("待补齐：无"))
        assertEquals(0 to 0, repo.extractStoryBibleFromNovel(project.id).getOrThrow())
        repo.dao.upsertEpisode(chapters[1].copy(sourceNovelText = "新正文").toEntity())
        assertTrue(repo.storyBibleCoverage(project.id).contains("待补齐：第2章"))
    }

    @Test
    fun offlineBibleRejectsScreenshotActionAndScenePseudoCharacters() = runTest {
        repo.dao.upsertProject(project.toEntity())
        val text = """
            单膝跪地说道：「我不会走。」周围并坐问道：「怎么办？」铺的边缘：「只是场景。」
            林清音抬头看着来人，轻声说道：「你终于回来了。」
            顾明轩冷笑一声，转身望向窗外，开口问道：「旧账怎么算？」
        """.trimIndent()
        repo.dao.upsertEpisode(chapter.copy(sourceNovelText = text).toEntity())

        repo.extractStoryBibleFromNovel(project.id).getOrThrow()

        val characters = repo.dao.getCharacters(project.id)
        assertEquals(setOf("林清音", "顾明轩"), characters.map { it.name }.toSet())
        assertTrue(characters.none { it.name in setOf("单膝跪地", "周围并坐", "铺的边缘") })
        assertTrue(characters.all { it.roleTag == "待确认" && it.voiceId.isEmpty() })
    }

    @Test
    fun localBibleUsesEvidenceAcrossChaptersAndKeepsNamesAndSceneLabelsConsistent() = runTest {
        repo.dao.upsertProject(project.toEntity())
        val first = "\"呼……\"她坐在昏暗的客厅，没等到像样的回答。\n\"姜秀妍，等等！\""
        val second = "姜秀妍穿过一条走廊。姜秀妍走进打眼一看就很贵的餐厅。电梯的走廊很窄。\n\"好。\"韩智宇回答。"
        repo.dao.upsertEpisodes(listOf(
            chapter.copy(sourceNovelText = first).toEntity(),
            chapter.copy(id = "b", episodeNumber = 2, sourceNovelText = second).toEntity()
        ))
        assertEquals(2 to 3, repo.extractStoryBibleFromNovel(project.id).getOrThrow())
        val names = repo.dao.getCharacters(project.id).map { it.name }.toSet()
        assertEquals(setOf("姜秀妍", "韩智宇"), names)
        assertEquals(setOf("走廊", "餐厅", "客厅"), repo.dao.getScenes(project.id).map { it.name }.toSet())
        val notes = checkNotNull(repo.dao.getProject(project.id)).storyBibleNotes
        assertTrue(notes, notes.contains("【核心人物】姜秀妍、韩智宇\n"))
        assertTrue(notes, notes.contains("【提取人物】姜秀妍、韩智宇\n"))
        assertFalse(notes.contains("【核心设定与主线】【第"))
        assertEquals(0 to 0, repo.extractStoryBibleFromNovel(project.id).getOrThrow())
    }

    @Test
    fun localBibleDoesNotDiscardLaterSpeakersOrPopulateAnonymousProse() = runTest {
        repo.dao.upsertProject(project.toEntity())
        val anonymous = "她拿到了一份像样的回答，三番试图说服他。别再跟我说了。"
        repo.dao.upsertEpisode(chapter.copy(sourceNovelText = anonymous).toEntity())
        assertEquals(0 to 0, repo.extractStoryBibleFromNovel(project.id).getOrThrow())
        assertTrue(checkNotNull(repo.dao.getProject(project.id)).storyBibleNotes.contains("本批未识别到明确姓名"))
        val names = listOf("林渊", "苏晚晴", "韩智宇", "姜秀妍", "云璃", "顾明轩", "沈舟")
        val dialogue = names.joinToString("\n") { "${it}说：“在。”" }
        repo.dao.upsertEpisode(chapter.copy(sourceNovelText = dialogue).toEntity())
        assertEquals(names.size to 0, repo.extractStoryBibleFromNovel(project.id).getOrThrow())
        assertEquals(names.toSet(), repo.dao.getCharacters(project.id).map { it.name }.toSet())
    }

    @Test
    fun unevenSplitPreservesSourceAndHistoryWithoutLeakingTheEnding() = runTest {
        repo.dao.upsertProject(project.toEntity())
        val text = "  雨中相遇，伞下告白。\r\n\r\n  幕后真凶终于露面。  "
        val original = chapter.copy(sourceNovelText = text, hookEnding = "真凶", storyMemorySummary = "真凶")
        repo.dao.upsertEpisode(original.toEntity())
        val shots = (1..10).map { n -> shot.copy(id = "s$n", shotIndex = n,
            narration = if (n == 10) "幕后真凶" else "雨中相遇") }
        repo.dao.upsertShots(shots.map { it.toEntity() })
        repo.projectArcStore().upsertArc(project.id,
            com.huangguo.drama.data.local.StoryArcGroup("v", "卷", episodeIds = listOf(original.id)))
        val snapshot = repo.saveEpisodeSnapshot(project.id, chapter.id, "拆分前").getOrThrow()
        val (a, b) = repo.splitEpisodeInHalf(chapter.id).getOrThrow()
        assertEquals(text, a.sourceNovelText + b.sourceNovelText)
        assertFalse((a.hookEnding + a.storyMemorySummary).contains("真凶"))
        assertEquals(9, repo.dao.getEpisodeShots(a.id).size)
        assertEquals(listOf(a.id, b.id), repo.projectArcStore().getArcConfig(project.id).arcs.single().episodeIds)
        val first = File(root, "first.wav").apply { writeText("A") }
        val second = File(root, "second.wav").apply { writeText("B") }
        repo.updateEpisodeBgmPath(a.id, first.path)
        repo.updateEpisodeBgmPath(b.id, second.path)
        val lowerShots = repo.dao.getEpisodeShots(b.id).map { it.toDomain() }
        repo.undoRedoManager.recordEdit(b.id, "下章台词", listOf(lowerShots.single().copy(dialogue = "旧台词")), lowerShots)
        val conflict = repo.mergeEpisodeWithNext(a.id).exceptionOrNull() as ChapterMusicRequired
        assertEquals(first.path, repo.getEpisodeBgmPath(a.id))
        assertEquals(second.path, repo.getEpisodeBgmPath(b.id))
        conflict.confirm(true).getOrThrow()
        val undo = checkNotNull(repo.undoRedoManager.peekUndo(a.id))
        assertEquals(10, undo.beforeShots.size)
        assertEquals("旧台词", undo.beforeShots.last().dialogue)
        assertEquals(repo.dao.getEpisodeShots(a.id).map { it.toDomain() }, undo.afterShots)
        assertEquals(second.path, repo.getEpisodeBgmPath(a.id))
        assertEquals(listOf(a.id), repo.projectArcStore().getArcConfig(project.id).arcs.single().episodeIds)
        assertEquals(snapshot.shots, repo.listEpisodeSnapshots(a.id).single { it.id == snapshot.id }.shots)
        assertTrue(repo.listEpisodeSnapshots(b.id).isEmpty())
    }

    @Test
    fun batchNeverRewritesPopulatedChaptersEvenWhenShotsAppearAfterPlanning() = runTest {
        val dao = repo.dao
        dao.upsertProject(project.toEntity())
        assertEquals(0, repo.batchAdaptChaptersFaithfully(project.id).getOrThrow())
        dao.upsertEpisode(chapter.toEntity())
        val count = repo.batchAdaptChaptersFaithfully(project.id, listOf(chapter.id)) { _, _, _ ->
            runBlocking { dao.upsertShot(shot.toEntity()) }
        }.getOrThrow()
        assertEquals(0, count)
        for (ids in listOf(emptyList(), listOf(chapter.id, chapter.id), listOf("foreign"))) {
            assertEquals(0, repo.batchAdaptChaptersFaithfully(project.id, ids) { _, _, _ -> error("无目标") }.getOrThrow())
        }
        assertEquals(listOf(shot), repo.adaptChapterIfEmpty(chapter.id).getOrThrow())
        assertEquals(shot.toEntity(), dao.getShot(shot.id))
        assertTrue(repo.listEpisodeSnapshots(chapter.id).isEmpty())
        for (status in listOf(ShotStatus.QUEUED, ShotStatus.SUBMITTING, ShotStatus.POLLING, ShotStatus.DOWNLOADING)) {
            val busy = shot.copy(status = status).toEntity()
            dao.upsertShot(busy)
            assertTrue(repo.adaptImportedChapterFaithfully(chapter.id).isFailure)
            assertTrue(repo.splitEpisodeInHalf(chapter.id).isFailure)
            assertEquals(busy, dao.getShot(shot.id))
        }
    }

    @Test
    fun staleSourceAndForeignIdCollisionLeaveNoPartialScriptOrAssets() = runTest {
        val dao = repo.dao
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(chapter.toEntity())
        val summaries = dao.getEpisodeSummaries(project.id)
        val next = chapter.copy(id = "next", episodeNumber = 2)
        val asset = CharacterAsset("new", project.id, "林舟", "男主", "短发", "黑衣")
        val changed = chapter.copy(sourceNovelText = "生成期间修改的原著")
        dao.upsertEpisode(changed.toEntity())
        assertTrue(runCatching {
            repo.appendScript(project, summaries, listOf(next), newCharacters = listOf(asset), sourceEpisodes = listOf(chapter))
        }.isFailure)
        val foreign = shot.copy(projectId = "other", episodeId = "other_ep").toEntity()
        dao.upsertShot(foreign)
        assertTrue(runCatching {
            repo.appendScript(project, summaries, listOf(next), listOf(shot.copy(episodeId = next.id)),
                newCharacters = listOf(asset), sourceEpisodes = listOf(changed))
        }.isFailure)
        assertNull(dao.getCharacter(asset.id))
        assertNull(dao.getEpisode(next.id))
        assertEquals(changed.toEntity(), dao.getEpisode(chapter.id))
        assertEquals(foreign, dao.getShot(shot.id))
    }

    @Test
    fun splitAndMergeInvalidateRenumberedExports() = runTest {
        val dao = repo.dao
        dao.upsertProject(project.toEntity())
        val first = chapter.copy(exportedVideoPath = "old.mp4", exportedAt = 12L)
        val following = first.copy(id = "b", episodeNumber = 2)
        dao.upsertEpisodes(listOf(first.toEntity(), following.toEntity()))
        repo.splitEpisodeInHalf(chapter.id).getOrThrow()
        assertEquals(3, dao.getEpisode(following.id)?.episodeNumber)
        assertTrue(dao.getEpisodeSummaries(project.id).all { it.exportedAt == 0L && it.exportedVideoPath.isEmpty() })
        dao.upsertEpisode(following.copy(episodeNumber = 3).toEntity())
        repo.mergeEpisodeWithNext(chapter.id).getOrThrow()
        assertEquals(2, dao.getEpisode(following.id)?.episodeNumber)
        assertTrue(dao.getEpisodeSummaries(project.id).all { it.exportedAt == 0L && it.exportedVideoPath.isEmpty() })
    }

    @Test
    fun snapshotRecoversDeletedTakesAndLegacyPlaybackWithoutOverwritingForeignRows() = runTest {
        val dao = repo.dao
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(chapter.toEntity())
        val path = File(root, "take.mp4").apply { writeText("video") }.path
        val finalShot = shot.copy(localVideoPath = path, status = ShotStatus.COMPLETED)
        val selected = ShotTake("t", shot.id, project.id, "local_demo", localVideoPath = path, isSelected = true)
        val alternative = selected.copy(id = "alt", isSelected = false, localVideoPath = File(root, "alt.mp4").apply { writeText("alt") }.path)
        dao.upsertShot(finalShot.toEntity())
        dao.upsertShotTake(selected.toEntity())
        dao.upsertShotTake(alternative.toEntity())
        val snap = repo.saveEpisodeSnapshot(project.id, chapter.id, "定稿").getOrThrow()
        dao.deleteShotCascade(shot.id)
        val other = selected.copy(shotId = "foreign", projectId = "other").toEntity()
        dao.upsertShotTake(other)
        assertTrue(repo.restoreEpisodeSnapshot(chapter.id, snap.id).isFailure)
        assertNull(dao.getShot(shot.id))
        assertEquals(listOf(other), dao.getShotTakes("foreign"))
        dao.deleteTakesByShot("foreign")
        repo.restoreEpisodeSnapshot(chapter.id, snap.id).getOrThrow()
        assertEquals(setOf(selected, alternative), dao.getShotTakes(shot.id).map { it.toDomain() }.toSet())
        val legacy = repo.episodeSnapshotStore.saveSnapshot(project.id, chapter.id, "旧版",
            listOf(finalShot.copy(localVideoPath = alternative.localVideoPath)))
        repo.restoreEpisodeSnapshot(chapter.id, legacy.id).getOrThrow()
        val pool = dao.getShotTakes(shot.id)
        assertEquals(2, pool.size)
        assertEquals(alternative.id, pool.single { it.isSelected }.id)
        assertEquals(selected.id, repo.listEpisodeSnapshots(chapter.id).first().takes!!.single { it.isSelected }.id)
    }

    @Test
    fun snapshotKeepsRemoteFinalAndANewerLocalAlternative() = runTest {
        val dao = repo.dao
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(chapter.toEntity())
        val remote = shot.copy(remoteVideoUrl = "https://example.invalid/clip.mp4", status = ShotStatus.COMPLETED)
        val take = ShotTake("remote", shot.id, project.id, "test", remoteVideoUrl = remote.remoteVideoUrl,
            localVideoPath = "", isSelected = true)
        dao.upsertShot(remote.toEntity())
        dao.upsertShotTake(take.toEntity())
        val snapshot = repo.saveEpisodeSnapshot(project.id, chapter.id, "远端定稿").getOrThrow()
        val path = File(root, "new.mp4").apply { writeText("new") }.path
        val newer = take.copy(id = "new", remoteVideoUrl = "", localVideoPath = path)
        dao.clearSelectedTakes(shot.id)
        dao.upsertShotTake(newer.toEntity())
        dao.upsertShot(remote.copy(remoteVideoUrl = "", localVideoPath = path).toEntity())
        val restored = repo.restoreEpisodeSnapshot(chapter.id, snapshot.id).getOrThrow().single()
        assertEquals(ShotStatus.COMPLETED, restored.status)
        assertEquals(remote.remoteVideoUrl, restored.remoteVideoUrl)
        assertEquals(setOf(take, newer.copy(isSelected = false)), dao.getShotTakes(shot.id).map { it.toDomain() }.toSet())
    }

    @Test
    fun currentDeliveryRequiresBothClipsAndMatchingExportButAdaptationOnlyNeedsShots() = runTest {
        val dao = repo.dao
        val header = "0000ftypisom0000"
        val movie = File(root, "movie.mp4").apply { writeText(header) }
        val clip = File(root, "clip.mp4").apply { writeText(header) }
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(chapter.copy(exportedVideoPath = movie.path, exportedAt = 1L).toEntity())
        dao.upsertShot(shot.copy(status = ShotStatus.COMPLETED, localVideoPath = clip.path).toEntity())
        suspend fun valid(mode: String = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT) =
            BatchGenerationWorker.isCurrentEpisodeDelivery(repo, project.id, chapter.id, mode, true)
        assertTrue(valid())
        clip.writeText("")
        assertFalse(valid())
        clip.writeText(header)
        movie.writeText("invalid".repeat(8))
        assertFalse(valid())
        movie.delete()
        assertFalse(valid())
        assertTrue(valid(BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS))
        dao.deleteShotCascade(shot.id)
        assertFalse(valid(BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS))
    }
}
