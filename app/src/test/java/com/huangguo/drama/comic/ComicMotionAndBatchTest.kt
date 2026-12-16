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
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import okhttp3.OkHttpClient
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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

}

class ComicMotionAndBatchTest {
    @get:Rule val temp = TemporaryFolder()

    // -------------------------------------------------------------------------
    // Comic Batch Tests
    // -------------------------------------------------------------------------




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
