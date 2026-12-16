package com.huangguo.drama.ui.agent

import androidx.work.WorkInfo
import com.huangguo.drama.agent.AgentChatMessage
import com.huangguo.drama.agent.AgentMessageRole
import com.huangguo.drama.agent.AgentToolInvocation
import com.huangguo.drama.agent.NovelAgentComicTools
import com.huangguo.drama.agent.ToolCallStatus
import com.huangguo.drama.work.BackgroundJobSpec
import com.huangguo.drama.work.BatchGenerationWorker
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ComicLibraryRefreshTest {
    @Test
    fun partialRenderFailureRefreshesPreviouslySuccessfulLibrary() {
        val previous = AgentToolInvocation("draft", NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
            "改编", status = ToolCallStatus.SUCCEEDED, finishedAtMs = 10)
        val render = AgentToolInvocation("render", NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
            "绘制", status = ToolCallStatus.RUNNING)
        fun key(vararg calls: AgentToolInvocation) = latestComicToolResultKey(listOf(
            AgentChatMessage("message", AgentMessageRole.ASSISTANT, "", toolInvocations = calls.toList())
        ))

        val before = key(previous)
        assertNotNull(before)
        assertEquals(before, key(previous, render))
        assertEquals(before, key(previous, render.copy(status = ToolCallStatus.WAITING_APPROVAL)))
        val partial = render.copy(status = ToolCallStatus.FAILED, finishedAtMs = 20, artifactPaths = listOf("saved.png"))
        assertNotEquals(before, key(previous, partial))
        assertEquals(key(previous, partial), key(previous, partial, previous.copy(toolName = "other")))
    }

    @Test
    fun partialFailureShowsSavedImagesWithoutReplacingThemWithAnEmptyFailure() {
        val draft = AgentToolInvocation("draft", NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
            "改编", status = ToolCallStatus.SUCCEEDED, payloadJson = """{"chapter_id":"draft"}""")
        val partial = AgentToolInvocation("render", NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
            "绘制", status = ToolCallStatus.FAILED, artifactPaths = listOf("saved.png"),
            payloadJson = """{"chapter_id":"book","panel_count":2,"ready_panel_count":1,"failed_panel_count":1}""")
        val failed = partial.copy(id = "failure", artifactPaths = emptyList(), payloadJson = """{"chapter_id":"empty"}""")
        val card = checkNotNull(latestComicResultCard(listOf(draft, partial, failed)))
        assertEquals("book", card.chapterId)
        assertEquals(1, card.failedPanelCount)
        assertEquals(listOf("saved.png"), card.previewImagePaths)
        assertEquals("draft", latestComicResultCard(listOf(draft, partial.copy(status = ToolCallStatus.RUNNING)))?.chapterId)
    }

    @Test
    fun onlyFinishedComicJobsInThisProjectRefreshTheLibrary() {
        fun work(state: WorkInfo.State, projectId: String = "book", mode: String = BatchGenerationWorker.MODE_BATCH_COMIC) =
            WorkInfo(UUID.randomUUID(), state, BackgroundJobSpec(mode, projectId = projectId).toTags())
        val finished = listOf(work(WorkInfo.State.SUCCEEDED), work(WorkInfo.State.FAILED), work(WorkInfo.State.CANCELLED))
        val ignored = listOf(work(WorkInfo.State.RUNNING), work(WorkInfo.State.ENQUEUED),
            work(WorkInfo.State.SUCCEEDED, "another"),
            work(WorkInfo.State.SUCCEEDED, mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT))
        assertEquals(finished.map { it.id }.toSet(), finishedComicBatchIds("book", finished + ignored))
    }
}
