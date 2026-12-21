package com.huangguo.drama.ui.comic

import androidx.compose.runtime.snapshots.Snapshot
import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicBibleStore
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicChapter
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// Only files, coroutine scheduling and snapshot state are involved. Keep these mutations out of
// Robolectric's reusable Android sandbox, where a previous UI test has installed a frame observer.
class ComicEditorIoTest {
    @get:Rule val temp = TemporaryFolder()

    @After
    fun dispatchFormChanges() {
        // These tests mutate Compose state without a composition or frame clock. Flush the
        // global snapshot here so subsequent Compose rules can reach idle before setContent.
        Snapshot.sendApplyNotifications()
    }

    @Test
    fun directoryAndBibleErrorsKeepDraftOpenAndRetryCannotOverwriteANewerVersion() = runTest {
        val root = temp.root
        val store = ComicBookStore(root)
        val bible = ComicBibleStore(root)
        val form = ComicFormSubmission()
        val project = File(root, "agent_comics/p")
        project.parentFile?.mkdirs()
        project.writeText("blocked")
        var closed = 0
        form.submit("无法准备漫画任务", { store.archiveChapters("p") }) { closed++ }
        assertTrue(form.error.orEmpty().contains("无法准备漫画任务"))
        val draft = ComicBibleState("p", seriesSeed = 12L)
        suspend fun save() = form.submit("保存失败", { bible.saveEditedBible(draft) }) { closed++ }
        save()
        assertTrue(form.error.orEmpty().contains("保存失败"))
        assertFalse(form.busy)
        assertEquals(0, closed)
        assertEquals("blocked", project.readText())
        assertTrue(project.delete())
        save()
        assertEquals(1, closed)
        assertNull(form.error)
        val first = checkNotNull(bible.loadBible("p"))
        assertEquals(draft.seriesSeed, first.seriesSeed)
        val edited = ComicBibleStore(root).saveEditedBible(first.copy(seriesSeed = 20))
        assertTrue(edited.updatedAtMs > first.updatedAtMs)
        form.submit("保存失败", { bible.saveEditedBible(first.copy(seriesSeed = 45)) }) { closed++ }
        assertTrue(form.error.orEmpty().contains("已变化"))
        assertEquals(1, closed)
        assertEquals(edited, bible.loadBible("p"))
        val file = File(project, "comic_bible.json")
        file.writeText("{broken")
        save()
        assertEquals(1, closed)
        assertEquals("{broken", file.readText())
    }

    @Test
    fun submissionIgnoresDoubleTapAndCancellationDoesNotReportSaveFailure() = runTest {
        val form = ComicFormSubmission()
        var actions = 0
        var closes = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            form.submit<Unit>("保存", { actions++; awaitCancellation() }) { closes++ }
        }
        assertTrue(form.busy)
        form.submit("保存", { actions++ }) { closes++ }
        assertEquals(1, actions)
        job.cancelAndJoin()
        assertFalse(form.busy)
        assertNull(form.error)
        assertEquals(0, closes)
        form.submit("保存", { actions++ }) { closes++ }
        assertEquals(2, actions)
        assertEquals(1, closes)
    }

    @Test
    fun pageTurnsAreCoalescedPerChapterAndFailuresDoNotAdvanceSavedPosition() = runTest {
        val store = ComicBookStore(temp.root)
        val a = store.saveChapter(ComicChapter("a", "p", 1, "初章"))
        val b = store.saveChapter(ComicChapter("b", "p", 2, "续章"))
        val writer = ComicReadingProgressWriter()
        val writes = mutableListOf<String>()
        val saved = mutableMapOf<String, Int>()
        val failures = mutableListOf<Throwable>()
        fun turn(chapter: ComicChapter, page: Int, storage: ComicBookStore = store) = launch {
            writer.save(chapter, write = {
                writes += "${chapter.id}:$page"
                storage.updateReadingProgress("p", chapter.id, page, expectedChapter = chapter)
            }, onSaved = { saved[it.id] = it.lastReadPageIndex }, onFailure = { failures += it })
        }
        turn(a, 1)
        turn(a, 2)
        val otherChapter = turn(b, 4)
        turn(a, 3).join()
        otherChapter.join()
        turn(a, 5, ComicBookStore(temp.root) { _, _ -> throw IOException("full") }).join()
        turn(a.copy(createdAtMs = a.createdAtMs + 1), 6).join()
        assertEquals(listOf("b:4", "a:3", "a:5", "a:6"), writes)
        assertEquals(listOf("full", "章节已变化，请刷新后重试"), failures.map { it.message })
        assertEquals(mapOf("a" to 3, "b" to 4), saved)
        assertEquals(3, ComicBookStore(temp.root).loadChapter("p", "a")?.lastReadPageIndex)
        assertEquals(4, ComicBookStore(temp.root).loadChapter("p", "b")?.lastReadPageIndex)
    }

    @Test
    fun pausingFlushesOnlyTheLatestOffsetWithoutWaitingForDebounce() = runTest {
        val writer = ComicReadingProgressWriter()
        val chapter = ComicChapter("a", "p", 1, "初章")
        val saved = mutableListOf<Int>()
        fun scroll(px: Int) = launch(start = CoroutineStart.UNDISPATCHED) {
            writer.save(chapter, { chapter.copy(lastReadPanelOffsetPx = px) },
                { saved += it.lastReadPanelOffsetPx }, { throw it })
        }
        scroll(23)
        val latest = scroll(77)
        writer.flushPending()
        latest.join()
        assertEquals(0L, testScheduler.currentTime)
        assertEquals(listOf(77), saved)
    }

    @Test
    fun supersededAndCancelledProgressWritesCannotReportStaleResults() = runTest {
        val writer = ComicReadingProgressWriter()
        val chapter = ComicChapter("a", "p", 1, "初章")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val saved = mutableListOf<Int>()
        val failures = mutableListOf<Throwable>()
        fun turn(write: suspend () -> ComicChapter?) = launch(start = CoroutineStart.UNDISPATCHED) {
            writer.save(chapter, write, { saved += it.lastReadPageIndex }, { failures += it })
        }
        val first = turn { entered.complete(Unit); release.await(); throw IOException("old") }
        entered.await()
        val latest = turn { chapter.copy(lastReadPageIndex = 2) }
        release.complete(Unit)
        first.join()
        latest.join()
        val started = CompletableDeferred<Unit>()
        val cancelled = turn { started.complete(Unit); awaitCancellation() }
        started.await()
        cancelled.cancelAndJoin()
        assertTrue(failures.isEmpty())
        assertEquals(listOf(2), saved)
    }
}
