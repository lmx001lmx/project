package com.huangguo.drama.comic

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import okhttp3.OkHttpClient
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import com.huangguo.drama.data.remote.BudgetExceededException

@RunWith(RobolectricTestRunner::class)
class ComicMotionRepositoryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun importPreservesSameNumberEpisodeAndChecksTakesAgainBeforeOverwrite() = runTest {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(app, DramaDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.dramaDao()
            val config = SecureConfigStore(app)
            val adapters = VideoModelAdapterRegistry(emptyList())
            val http = OkHttpClient()
            val repo = DramaRepository(dao, config, adapters,
                VideoGenerationCoordinator(dao, config, adapters, http, temp.newFolder("shots")),
                LlmScriptGenerator(HttpAdapterSupport(http)), LocalDramaVideoSynthesizer(), EpisodeVideoAssembler(app),
                temp.newFolder("theater"), temp.newFolder("exports"), roomDatabase = db)
            val id = "project"
            dao.upsertProject(DramaProject(id, "film", DramaGenre.NOVEL_GENERAL, "story").toEntity())
            val film = Episode("motion_ch", id, 1, "film", "story", exportedVideoPath = "film.mp4", exportedAt = 123)
            val shot = StoryboardShot("old", film.id, id, 1, visualPrompt = "street", dialogue = "hello")
            val take = ShotTake("take", shot.id, id, "local_demo", localVideoPath = "take.mp4", isSelected = true)
            dao.upsertEpisode(film.toEntity())
            dao.upsertShot(shot.toEntity())
            dao.upsertShotTake(take.toEntity())
            val store = ComicBookStore(temp.root)
            val source = writeComicTestPng(store.panelImageFile(id, "ch", "p", 1))
            val chapter = store.saveChapter(ComicChapter("ch", id, 1, "comic", panels = listOf(
                ComicPanel("p", 0, visualPrompt = "rain", status = ComicPanelStatus.READY, imagePath = source.path))))
            val original = checkNotNull(repo.inspectComicMotionConflict(id, film.id))
            val motion = repo.importComicMotion(chapter)
            assertTrue(motion.id != film.id && motion.episodeNumber == 2)
            assertEquals("", ComicBookPlanner.sourceText(motion))
            assertEquals("story", ComicBookPlanner.sourceText(film))
            assertEquals("小说原文", ComicBookPlanner.sourceText(motion.copy(sourceNovelText = " 小说原文\n")))
            assertEquals(original, repo.inspectComicMotionConflict(id, film.id))
            val keyframe = File(dao.getEpisodeShots(motion.id).single().keyframeLocalPath)
            assertTrue(keyframe != source && keyframe.readBytes().contentEquals(source.readBytes()))
            val edited = take.copy(note = "edited")
            dao.upsertShotTake(edited.toEntity())
            assertTrue(runCatching { repo.importComicMotion(chapter, original) }.isFailure)
            assertEquals(listOf(keyframe), repo.keyframesDir.listFiles().orEmpty().toList())
            assertEquals(film.toEntity(), dao.getEpisode(film.id))
            val confirmed = checkNotNull(repo.inspectComicMotionConflict(id, film.id))
            repo.importComicMotion(chapter, confirmed)
            val snapshot = repo.listEpisodeSnapshots(film.id).single()
            assertEquals(listOf(edited), snapshot.takes)
            assertEquals(shot.id, snapshot.shots.single().id)
            assertTrue(dao.getEpisodeShots(film.id).single().id != shot.id)
        } finally {
            db.close()
        }
    }
}

class ComicMotionAndBatchTest {
    @get:Rule val temp = TemporaryFolder()

    // -------------------------------------------------------------------------
    // ComicMotionBridge Tests
    // -------------------------------------------------------------------------

    @Test
    fun buildMotionEpisodeAndShotsSortsPanelsAndMapsPromptsAndKeyframes() {
        val panelSecond = ComicPanel(
            id = "p2",
            panelIndex = 2,
            visualPrompt = "hero drawing glowing sword in rain",
            cameraAngle = "low angle wide shot",
            bubbles = listOf(
                ComicSpeechBubble(
                    id = "b2",
                    speaker = "林墨",
                    text = "今天必须分出胜负！",
                    type = ComicBubbleType.SHOUT
                )
            ),
            imagePath = "/storage/comic/ch1/p2.png",
            status = ComicPanelStatus.READY
        )
        val panelFirst = ComicPanel(
            id = "p0",
            panelIndex = 0,
            visualPrompt = "misty bamboo valley at dawn",
            cameraAngle = "close-up",
            bubbles = listOf(
                ComicSpeechBubble(
                    id = "b0",
                    text = "三年前的那场雨，从未真正停过。",
                    type = ComicBubbleType.NARRATION
                )
            ),
            imagePath = "/storage/comic/ch1/p0.png",
            status = ComicPanelStatus.PENDING
        )
        val panelMiddle = ComicPanel(
            id = "p1",
            panelIndex = 1,
            visualPrompt = "silver blade unsheathing with sparks",
            cameraAngle = "medium shot",
            bubbles = listOf(
                ComicSpeechBubble(
                    id = "b1_speech",
                    speaker = "苏璃",
                    text = "小心背后！",
                    type = ComicBubbleType.SPEECH
                ),
                ComicSpeechBubble(
                    id = "b1_thought",
                    speaker = "",
                    text = "这一招比预想的快。",
                    type = ComicBubbleType.THOUGHT
                ),
                ComicSpeechBubble(
                    id = "b1_sfx",
                    text = "锵——",
                    type = ComicBubbleType.SFX
                ),
                ComicSpeechBubble(
                    id = "b1_narr",
                    text = "剑气瞬间撕裂夜幕。",
                    type = ComicBubbleType.NARRATION
                )
            ),
            imagePath = "/storage/comic/ch1/p1.png",
            status = ComicPanelStatus.READY
        )

        val chapter = ComicChapter(
            id = "ch_001",
            projectId = "proj_99",
            chapterNumber = 1,
            title = "雨夜断剑",
            artStyle = ComicArtStyle.GUOFENG_INK,
            panels = listOf(panelSecond, panelFirst, panelMiddle)
        )

        val (episode, shots) = ComicMotionBridge.buildMotionEpisodeAndShots(
            chapter = chapter,
            projectId = "proj_99",
            episodeNumber = 3
        )

        assertEquals("motion_ch_001", episode.id)
        assertEquals("proj_99", episode.projectId)
        assertEquals(3, episode.episodeNumber)
        assertEquals("雨夜断剑", episode.title)
        assertTrue(episode.synopsis.contains("雨夜断剑"))

        assertEquals(3, shots.size)

        // Panel 0 (PENDING -> keyframeLocalPath should remain empty)
        val shot0 = shots[0]
        assertEquals(1, shot0.shotIndex)
        assertEquals("motion_ch_001_p0", shot0.id)
        assertEquals("close-up，轻微推镜动态漫镜头：misty bamboo valley at dawn", shot0.visualPrompt)
        assertEquals("", shot0.dialogue)
        assertEquals("三年前的那场雨，从未真正停过。", shot0.narration)
        assertEquals("", shot0.keyframeLocalPath)
        assertEquals(ShotScale.CU, shot0.scale)
        assertEquals(CameraMovement.PUSH_IN, shot0.cameraMovement)
        assertEquals(ShotStatus.DRAFT, shot0.status)

        // Preview models never borrow a comic media path.
        val shot1 = shots[1]
        assertEquals(2, shot1.shotIndex)
        assertEquals("medium shot，轻微推镜动态漫镜头：silver blade unsheathing with sparks", shot1.visualPrompt)
        assertEquals("苏璃：小心背后！\n这一招比预想的快。", shot1.dialogue)
        assertFalse(shot1.dialogue.contains("锵——"))
        assertEquals("剑气瞬间撕裂夜幕。", shot1.narration)
        assertEquals("锵——", shot1.sfxCue)
        assertEquals("", shot1.keyframeLocalPath)
        assertEquals(ShotScale.MS, shot1.scale)

        // Panel 2 uses the wide shot scale.
        val shot2 = shots[2]
        assertEquals(3, shot2.shotIndex)
        assertEquals("low angle wide shot，轻微推镜动态漫镜头：hero drawing glowing sword in rain", shot2.visualPrompt)
        assertEquals("林墨：今天必须分出胜负！", shot2.dialogue)
        assertEquals("", shot2.narration)
        assertEquals("", shot2.keyframeLocalPath)
        assertEquals(ShotScale.WS, shot2.scale)
    }

    @Test
    fun independentMotionCopiesSurviveEitherDeletionAndRollBackPartialFailure() {
        val store = ComicBookStore(temp.root)
        val source = writeComicTestPng(store.panelImageFile("project", "ch", "p"))
        val panel = ComicPanel("p", 0, visualPrompt = "rain", status = ComicPanelStatus.READY, imagePath = source.path)
        val chapter = store.saveChapter(ComicChapter("ch", "project", 1, "title", panels = listOf(panel)))
        val dir = temp.newFolder("keyframes")
        fun convert(input: ComicChapter) = ComicMotionBridge.buildMotionEpisodeAndShots(input, "project", 1,
            targetKeyframesDir = dir)
        val failed = runCatching { convert(chapter.copy(panels = listOf(panel, panel.copy(id = "q", imagePath = "missing")))) }
        assertTrue(failed.isFailure && dir.listFiles()!!.isEmpty())
        val first = File(convert(chapter).second.single().keyframeLocalPath)
        assertTrue(first.delete() && source.exists())
        val (episode, shots) = convert(chapter)
        assertTrue(episode.synopsis.contains("sourceComicChapterId=ch"))
        val copy = File(shots.single().keyframeLocalPath)
        assertTrue(copy.parentFile == dir && copy.readBytes().contentEquals(source.readBytes()))
        assertTrue(store.deleteChapter("project", "ch"))
        assertTrue(!source.exists() && ComicExporter.isDecodableImage(copy))
    }

    @Test
    fun buildMotionEpisodeAndShotsClampsDurationBetweenThreeAndEightSeconds() {
        val noBubblePanel = ComicPanel(
            id = "p_empty",
            panelIndex = 0,
            visualPrompt = "silent cliffside",
            bubbles = emptyList()
        )
        val shortBubblePanel = ComicPanel(
            id = "p_short",
            panelIndex = 1,
            visualPrompt = "quick glance",
            bubbles = listOf(
                ComicSpeechBubble(id = "b_s", speaker = "甲", text = "嗯。", type = ComicBubbleType.SPEECH)
            )
        )
        val mediumBubblePanel = ComicPanel(
            id = "p_med",
            panelIndex = 2,
            visualPrompt = "hallway conversation",
            bubbles = listOf(
                ComicSpeechBubble(
                    id = "b_m",
                    speaker = "乙",
                    text = "我们必须在天亮之前赶回城门，否则一切都晚了。",
                    type = ComicBubbleType.SPEECH
                )
            )
        )
        val longBubblePanel = ComicPanel(
            id = "p_long",
            panelIndex = 3,
            visualPrompt = "ancient scroll reveal",
            bubbles = listOf(
                ComicSpeechBubble(
                    id = "b_l",
                    text = "这是一段非常漫长的旁白与台词内容，用来验证当单格漫画气泡文本超过一百字时，动态漫镜头时长依然被严格限制在八秒上限之内，不会因为文字过长而破坏节奏。",
                    type = ComicBubbleType.NARRATION
                )
            )
        )

        val chapter = ComicChapter(
            id = "ch_dur",
            projectId = "proj_1",
            chapterNumber = 2,
            title = "节奏测试",
            panels = listOf(noBubblePanel, shortBubblePanel, mediumBubblePanel, longBubblePanel)
        )

        val (_, shotsWithDefault2) = ComicMotionBridge.buildMotionEpisodeAndShots(
            chapter = chapter,
            projectId = "proj_1",
            episodeNumber = 2,
            defaultShotDurationSec = 2 // below min 3 -> clamped to 3
        )
        assertEquals(3, shotsWithDefault2[0].durationSeconds)
        assertEquals(3, shotsWithDefault2[1].durationSeconds)
        assertTrue(shotsWithDefault2[2].durationSeconds in 3..8)
        assertEquals(8, shotsWithDefault2[3].durationSeconds)

        val (_, shotsWithDefault12) = ComicMotionBridge.buildMotionEpisodeAndShots(
            chapter = chapter,
            projectId = "proj_1",
            episodeNumber = 2,
            defaultShotDurationSec = 12 // above max 8 -> clamped to 8
        )
        assertEquals(8, shotsWithDefault12[0].durationSeconds)
    }

    // -------------------------------------------------------------------------
    // ComicBatchCoordinator Tests
    // -------------------------------------------------------------------------

    @Test
    fun runBatchChaptersExecutesAllChaptersAndReportsProgress() = runTest {
        val coordinator = ComicBatchCoordinator()
        val inputs = listOf(
            ComicBatchChapterInput(chapterNumber = 1, title = "第一章", text = "内容1"),
            ComicBatchChapterInput(chapterNumber = 2, title = "第二章", text = "内容2"),
            ComicBatchChapterInput(chapterNumber = 3, title = "第三章", text = "内容3")
        )
        val observedStages = mutableListOf<Pair<Int, String>>()

        val result = coordinator.runBatchChapters(
            chapters = inputs,
            onStageUpdate = { chapterNo, stage -> observedStages += chapterNo to stage }
        ) { input, reportStage ->
            reportStage("分镜改编")
            reportStage("逐格绘制")
            "comic_ch_${input.chapterNumber}"
        }

        assertFalse(result.isRunning)
        assertEquals(3, result.totalChapters)
        assertEquals(3, result.completedChapters)
        assertEquals(3, result.currentChapterNumber)
        assertEquals(listOf("comic_ch_1", "comic_ch_2", "comic_ch_3"), result.completedChapterIds)
        assertTrue(result.failedChapterNumbers.isEmpty())
        assertEquals(result, coordinator.progress.value)
        assertTrue(observedStages.contains(1 to "分镜改编"))
        assertTrue(observedStages.contains(3 to "逐格绘制"))
    }

    @Test
    fun runBatchChaptersContinuesAfterSingleChapterFailure() = runTest {
        val coordinator = ComicBatchCoordinator()
        val inputs = listOf(
            ComicBatchChapterInput(chapterNumber = 1, title = "第一章", text = "内容1"),
            ComicBatchChapterInput(chapterNumber = 2, title = "第二章", text = "内容2"),
            ComicBatchChapterInput(chapterNumber = 3, title = "第三章", text = "内容3")
        )

        val result = coordinator.runBatchChapters(inputs) { input, _ ->
            if (input.chapterNumber == 2) {
                throw IllegalStateException("网络超时")
            }
            "comic_ch_${input.chapterNumber}"
        }

        assertFalse(result.isRunning)
        assertEquals(3, result.totalChapters)
        assertEquals(2, result.completedChapters)
        assertEquals(listOf("comic_ch_1", "comic_ch_3"), result.completedChapterIds)
        assertEquals(listOf(2), result.failedChapterNumbers)
        assertEquals(result, coordinator.progress.value)
    }

    @Test
    fun runBatchChaptersStrictlyRethrowsCancellationException() = runTest {
        val coordinator = ComicBatchCoordinator()
        val inputs = listOf(
            ComicBatchChapterInput(chapterNumber = 1, title = "第一章", text = "内容1"),
            ComicBatchChapterInput(chapterNumber = 2, title = "第二章", text = "内容2")
        )
        var chapter2Visited = false

        try {
            coordinator.runBatchChapters(inputs) { input, _ ->
                if (input.chapterNumber == 1) {
                    throw CancellationException("外部协程已取消")
                }
                chapter2Visited = true
                "comic_ch_${input.chapterNumber}"
            }
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }

        assertFalse(chapter2Visited)
        val snapshot = coordinator.progress.value
        assertFalse(snapshot.isRunning)
        assertTrue(snapshot.failedChapterNumbers.isEmpty())
        assertTrue(snapshot.completedChapterIds.isEmpty())
        assertEquals("已取消", snapshot.currentStage)
    }

    @Test
    fun alternatingBatchInputsKeepTheirIdsAndAnEditedChapterStopsResume() = runTest {
        val store = ComicBookStore(temp.root)
        val legacy = File(temp.root, "batch.json")
        val a = listOf(ComicBatchChapterInput(1, "开篇", "第一稿"))
        val b = listOf(a.single().copy(text = "第二稿"))
        val ids = mutableListOf<String>()
        suspend fun start(inputs: List<ComicBatchChapterInput>) {
            val coordinator = ComicBatchCoordinator(comicBatchFile(legacy, inputs), loadChapter = { store.loadChapter("proj", it) })
            coordinator.runBatchChapters(inputs) { input, _ ->
                ids += input.chapterId
                val task = store.beginTask("proj", input.chapterId, create = true,
                    batch = kotlinx.coroutines.currentCoroutineContext()[ComicBatchGuard])
                try {
                    store.commitAdaptation(task, ComicChapter(input.chapterId, "proj", 1, input.title,
                        panels = listOf(ComicPanel("p", 0, visualPrompt = input.text))))
                } finally { store.finishTask(task) }
                throw BudgetExceededException("中断")
            }
        }
        for (inputs in listOf(a, b)) assertTrue(runCatching { start(inputs) }.exceptionOrNull() is BudgetExceededException)
        assertEquals(2, ids.distinct().size)
        val original = store.loadChapter("proj", ids.first())!!
        val edited = store.saveChapter(original.copy(format = ComicFormat.MANGA_PAGE, title = "手改稿"))
        assertTrue(runCatching { start(a) }.exceptionOrNull() is ComicResumeConflict)
        assertEquals(2, ids.size)
        assertEquals(edited, store.loadChapter("proj", ids.first()))
    }

    @Test
    fun mismatchedChapterResultCannotInvalidatePreviouslyCompletedWork() = runTest {
        val file = File(temp.root, "ids.json")
        val inputs = (1..2).map { ComicBatchChapterInput(it, "ch$it", "story") }
        val error = runCatching {
            ComicBatchCoordinator(file).runBatchChapters(inputs) { chapter, _ ->
                if (chapter.chapterNumber == 1) chapter.chapterId else "unrelated"
            }
        }.exceptionOrNull()
        assertTrue(error is ComicResumeConflict)
        val resumed = mutableListOf<Int>()
        ComicBatchCoordinator(file).runBatchChapters(inputs) { chapter, _ ->
            resumed += chapter.chapterNumber
            chapter.chapterId
        }
        assertEquals(listOf(2), resumed)
    }

    @Test
    fun budgetStopPersistsCompletedAndUnfinishedChapterIdsAcrossRestart() = runTest {
        val manifest = File(temp.root, "batch.json").apply { writeText("{") }
        val inputs = (1..3).map { ComicBatchChapterInput(chapterNumber = it, title = "ch$it", text = "story") }
        val visited = mutableListOf<String>()
        try {
            ComicBatchCoordinator(manifest).runBatchChapters(inputs) { chapter, _ ->
                visited += chapter.chapterId
                if (chapter.chapterNumber == 2) throw BudgetExceededException("stop")
                chapter.chapterId
            }
            fail("budget must stop the batch")
        } catch (_: BudgetExceededException) { }
        assertEquals(2, visited.size)
        assertEquals("{", temp.root.listFiles()!!.single { it.extension == "corrupt" }.readText())
        manifest.writeText(manifest.readText().replaceFirst("{", """{"future":1,"""))
        val result = ComicBatchCoordinator(manifest).runBatchChapters(inputs) { chapter, _ ->
            visited += chapter.chapterId
            chapter.chapterId
        }
        assertEquals(4, visited.size)
        assertEquals(visited[1], visited[2])
        assertEquals(visited.distinct(), result.completedChapterIds)
    }

    @Test
    fun supersededBatchCannotClearNewProgress() = runTest {
        val coordinator = ComicBatchCoordinator()
        val started = CompletableDeferred<Unit>()
        val inputs = listOf(ComicBatchChapterInput(chapterNumber = 1, title = "a", text = "b"))
        val old = async { coordinator.runBatchChapters(inputs) { _, _ ->
            started.complete(Unit)
            kotlinx.coroutines.awaitCancellation()
        } }
        started.await()
        val oldId = coordinator.progress.value.taskId
        val next = coordinator.runBatchChapters(inputs) { _, _ -> "new" }
        old.join()
        coordinator.cancelCurrentBatch(oldId)
        assertTrue(old.isCancelled)
        assertEquals(next, coordinator.progress.value)
        assertEquals(listOf("new"), next.completedChapterIds)
    }

    @Test
    fun cancelCurrentBatchCancelsActiveBatchJobCleanly() = runTest {
        val coordinator = ComicBatchCoordinator()
        val inputs = listOf(
            ComicBatchChapterInput(chapterNumber = 1, title = "第一章", text = "内容1"),
            ComicBatchChapterInput(chapterNumber = 2, title = "第二章", text = "内容2")
        )
        val chapter2Started = CompletableDeferred<Unit>()
        val neverCompletes = CompletableDeferred<String>()

        val deferred = async {
            coordinator.runBatchChapters(inputs) { input, _ ->
                if (input.chapterNumber == 1) {
                    "comic_ch_1"
                } else {
                    chapter2Started.complete(Unit)
                    neverCompletes.await()
                }
            }
        }

        chapter2Started.await()
        assertTrue(coordinator.progress.value.isRunning)
        assertEquals(1, coordinator.progress.value.completedChapters)

        coordinator.cancelCurrentBatch()

        try {
            deferred.await()
            fail("Expected CancellationException after cancelCurrentBatch()")
        } catch (_: CancellationException) {
            // expected
        }

        val finalState = coordinator.progress.value
        assertFalse(finalState.isRunning)
        assertEquals(listOf("comic_ch_1"), finalState.completedChapterIds)
        assertTrue(finalState.failedChapterNumbers.isEmpty())
        assertEquals("已取消", finalState.currentStage)
    }

    @Test
    fun prepareBatchManifestListsIncompleteBatchesAndDiscardsCleanly() = runTest {
        val inputs = listOf(
            ComicBatchChapterInput(1, "第一章", "正文1"),
            ComicBatchChapterInput(2, "第二章", "正文2")
        )
        val meta = ComicBatchJobMetadata(
            projectId = "proj_batch_ui",
            projectTitle = "测试漫画",
            format = ComicFormat.MANGA_PAGE,
            artStyle = ComicArtStyle.BW_MANGA_TONE,
            readingDirection = ComicReadingDirection.RTL,
            enableQualityGate = true,
            chapters = inputs
        )
        val batchesDir = File(temp.root, "comic_batches").apply { mkdirs() }
        val manifestFile = ComicBatchCoordinator.prepareBatchManifestFile(
            filesDir = temp.root,
            legacyFile = File(batchesDir, "proj_batch_ui_00000000-0000-0000-0000-000000000001.json"),
            metadata = meta
        )
        val listedBefore = ComicBatchCoordinator.listIncompleteBatches(temp.root, "proj_batch_ui")
        assertEquals(1, listedBefore.size)
        assertEquals(0, listedBefore.first().completedChapters)
        assertEquals(2, listedBefore.first().totalChapters)

        val error = runCatching {
            ComicBatchCoordinator(manifestFile).runBatchChapters(inputs, metadata = meta) { input, _ ->
                if (input.chapterNumber == 2) throw IllegalStateException("network drop")
                input.chapterId
            }
        }
        val listedMid = ComicBatchCoordinator.listIncompleteBatches(temp.root, "proj_batch_ui")
        assertEquals(1, listedMid.size)
        assertEquals(1, listedMid.first().completedChapters)
        assertEquals(setOf(1), listedMid.first().completedChapterNumbers)
        assertEquals(ComicArtStyle.BW_MANGA_TONE, listedMid.first().metadata.artStyle)
        assertTrue(ComicBatchCoordinator.discardBatchManifest(temp.root, manifestFile))
        assertTrue(ComicBatchCoordinator.listIncompleteBatches(temp.root, "proj_batch_ui").isEmpty())
        assertTrue(error.isSuccess)
    }
}
