package com.huangguo.drama.agent

import com.huangguo.drama.domain.ParsedNovelBook
import com.huangguo.drama.domain.ParsedNovelChapter
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AgentAuditRegressionTest {
    @get:Rule val files = TemporaryFolder()
    private val chapter = Episode("ep", "book", 1, "归途", "", sourceNovelText = "“等我回来。”")
    private val shot = StoryboardShot("shot", "ep", "book", 1, visualPrompt = "雨夜", dialogue = "等我回来。")

    @Test fun sceneConceptArtRequiresUniqueProjectScopedMatch() {
        val first = com.huangguo.drama.domain.model.SceneAsset("one", "book", "客栈", "雨夜")
        val second = first.copy(id = "two")
        val scenes = listOf(first, second, first.copy(id = "other", projectId = "other"))
        fun select(id: String, name: String) = selectSceneForConceptArt("book", scenes, id, name)
        assertEquals(second, select("two", "客栈"))
        assertEquals(first, selectSceneForConceptArt("book", listOf(first), "", "客栈"))
        assertTrue(runCatching { select("", "客栈") }.isFailure)
        assertTrue(runCatching { select("", "") }.isFailure)
        assertTrue(runCatching { select("one", "码头") }.isFailure)
        assertTrue(runCatching { select("other", "") }.isFailure)
    }

    @Test fun reviewedStructureOverridesExcerptsAndDamageNeverFallsBackToInline() = runTest {
        val book = ParsedNovelBook("雨夜", 100003, listOf(
            ParsedNovelChapter(1, "卷首 · 雨", "雨".repeat(100000), 100000),
            ParsedNovelChapter(2, "终曲", "末章记", 3)
        ))
        val file = AgentSessionStore(files.root).saveAttachedNovelText("s", book.bookTitle, "preview", book)
        for (n in 1999..2001) assertEquals(book, resolveNovelImport(file.path, "雨".repeat(n), "节选"))
        val rows = book.chapters.map { chapter.copy(episodeNumber = it.chapterNumber, title = it.title, sourceNovelText = it.content) }
        verifyImportedBook(book, rows)
        assertTrue(runCatching { verifyImportedBook(book, rows.reversed()) }.isFailure)
        assertTrue(runCatching { verifyImportedBook(book, rows.dropLast(1)) }.isFailure)
        file.appendText("损坏")
        assertTrue(runCatching { resolveNovelImport(file.path, "节选", "") }.isFailure)
        assertTrue(file.isFile)
    }

    private fun offlineCore(slots: AgentModelSlotStore, initial: AgentSessionState? = null): NovelAgentCore {
        val client = NovelAgentClient(OkHttpClient.Builder().addInterceptor { error("offline") }.build())
        return NovelAgentCore(slots, AgentSessionStore(files.root), client,
            object : NovelToolExecutor {
                override fun toolSpecs() = emptyList<AgentToolSpec>()
                override suspend fun execute(toolName: String, argsJson: String, context: ToolExecutionContext) = error("offline")
            }, initialSession = initial)
    }

    @Test fun policyRefreshPreservesPendingRequestAndNeverRestoresAnOlderChat() = runTest {
        val slots = AgentModelSlotStore(files.root)
        val request = AgentApprovalRequest("pending", ApprovalKind.CHARACTER_PORTRAITS, "定妆", "待确认")
        val core = offlineCore(slots, AgentSessionState("old", pendingApproval = request))
        backgroundScope.launch { core.observeApprovalPolicy() }
        val restored = AgentApprovalPolicy(budgetCapCny = 31.0)
        slots.saveApprovalPolicy(restored)
        assertEquals(request, core.sessionState.first { it.approvalPolicy == restored }.pendingApproval)
        val next = core.createNewSession("book")
        val edited = restored.copy(budgetCapCny = 42.0)
        core.updateApprovalPolicy(edited)
        val current = core.sessionState.first { it.approvalPolicy == edited }
        assertEquals(next.sessionId, current.sessionId)
        assertEquals(null, current.pendingApproval)
    }

    @Test fun appendedBookContinuesInProjectCoordinatesAndComicIndexHasIndependentCursor() {
        val chapters = (1..1500).toList()
        val read = mutableListOf<Int>()
        var offset = 27
        while (true) {
            val page = buildJsonObject {
                val initial = read.isEmpty()
                putChapterIndex(if (initial) chapters.drop(27) else chapters, if (initial) 0 else offset,
                    projectOffset = if (initial) 27 else 0) { buildJsonObject { put("number", it); put("title", "长章".repeat(40)) } }
                putChapterIndex(chapters, 300, comics = true) { buildJsonObject { put("number", it) } }
            }
            assertTrue(page.toString().length < 25_000)
            assertEquals(301, page.getValue("comic_chapters").jsonArray.first().jsonObject.int("number"))
            assertTrue(requireNotNull(page.int("next_comic_offset")) > 300)
            val rows = page.getValue("episodes").jsonArray
            assertTrue(rows.isNotEmpty())
            read += rows.map { requireNotNull(it.jsonObject.int("number")) }
            offset = page.int("next_episode_offset") ?: break
            assertEquals(27 + read.size, offset)
        }
        assertEquals(chapters.drop(27), read)
    }

    @Test fun longSourcePagesReassembleExactlyAcrossUnicodeAndJsonEscapes() {
        val source = "雨".repeat(23_999) + "🌧" + "\n\"\\".repeat(20_000) + "尾声"
        val episode = chapter.copy(sourceNovelText = source)
        val read = StringBuilder()
        do {
            val page = chapterSourcePage(episode, 3, read.length)
            assertTrue(page.toString().length < CompactionConfig().maxTotalChars)
            val part = page.str("source_novel_text")
            assertTrue(part.isNotEmpty() && !part.last().isHighSurrogate())
            read.append(part)
            assertEquals(read.length < source.length, page.bool("has_more"))
            assertEquals(read.length.takeIf { it < source.length }, page.int("next_offset"))
        } while (read.length < source.length)
        assertEquals(source, read.toString())
        assertTrue(runCatching { chapterSourcePage(episode, 3, 24_000) }.isFailure)
    }

    @Test fun pendingApprovalCannotBeCompactedOrRestoredOverNewEmptySession() = runTest {
        val store = AgentSessionStore(files.root)
        val args = """{"custom_text":"${"原文".repeat(26_000)}"}"""
        val call = AgentToolInvocation("call", NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER, "改编", args, ToolCallStatus.WAITING_APPROVAL)
        val request = AgentApprovalRequest("pending", ApprovalKind.CHARACTER_PORTRAITS, "定妆", "待确认", toolInvocationId = call.id)
        store.saveSession(AgentSessionState("paused", pendingApproval = request, messages = listOf(
            AgentChatMessage("msg", AgentMessageRole.ASSISTANT, "", toolInvocations = listOf(call)))))
        val slots = AgentModelSlotStore(files.root)
        val fresh = offlineCore(slots)
        val placeholder = fresh.sessionState.value.sessionId
        val created = fresh.createNewSession()
        assertFalse(fresh.restoreLatestSessionIfAvailable(placeholder))
        assertEquals(created.sessionId, fresh.sessionState.value.sessionId)
        val restarted = offlineCore(slots)
        assertTrue(restarted.restoreLatestSessionIfAvailable())
        assertEquals(request.id, restarted.sessionState.value.pendingApproval?.id)
        assertFalse(restarted.compactContextNow())
        assertEquals(args, store.loadSession("paused")!!.messages.single().toolInvocations.single().argumentsJson)
    }

    @Test fun portraitApprovalChangesWithSamePathReplacementAndOnlyOwnedImagesAreSelectable() {
        val image = files.newFile("actor.png").apply { writeText("v1") }
        val actor = CharacterAsset("a", "book", "林晚", "主角", "黑发", "蓝衣", image.canonicalPath)
        val before = portraitVersion("book", listOf(actor), emptyList())
        assertEquals(null, authorizedVisionPath(image.canonicalPath, listOf("other.png")))
        assertEquals(image.canonicalPath, authorizedVisionPath(image.canonicalPath, listOf(actor.referenceImageUrl)))
        assertNotEquals(before, portraitVersion("book", listOf(actor.copy(wardrobePrompt = "白衣")), emptyList()))
        image.writeText("v2")
        assertNotEquals(before, portraitVersion("book", listOf(actor), emptyList()))
    }

    @Test fun repeatedCallIsPairedOnceButAnotherToolAndNextTurnSurvive() {
        val core = offlineCore(AgentModelSlotStore(files.root))
        val call = AgentLlmToolCall("x", "import_novel_text", """{"title":"雨","novel_text":"全文"}""")
        val calls = core.deduplicateToolCalls(listOf(call, call.copy(argumentsJson = """{"novel_text":"全文", "title":"雨"}"""),
            call.copy(name = "get_project_status")))
        assertEquals(listOf("x", "x_dup2"), calls.map { it.id })
        assertEquals(1, core.deduplicateToolCalls(listOf(call), setOf("x")).size)
        val state = AgentSessionState("s", projectAspectRatio = "9:16", messages = listOf(
            AgentChatMessage("m", AgentMessageRole.ASSISTANT, "", toolInvocations = calls.map {
                AgentToolInvocation(it.id, it.name, it.name, it.argumentsJson, payloadJson = "{}")
            })
        ))
        val messages = core.buildLlmConversation(state)
        assertEquals(calls.map { it.id }, messages.filter { it.role == "tool" }.map { it.toolCallId })
        for (ratio in listOf("16:9", "9:16", "21:9")) {
            val system = core.buildSystemPrompt(state.copy(projectAspectRatio = ratio))
            assertTrue(system.contains(ratio))
            if (ratio != "16:9") assertFalse(system.contains("16:9"))
        }
    }

    @Test fun bodySearchAndDeleteAreScopedToOneConversation() = runTest {
        val store = AgentSessionStore(files.root)
        for (id in listOf("first", "second")) store.saveSession(AgentSessionState(id, projectId = "same", messages = listOf(
            AgentChatMessage("1", AgentMessageRole.USER, "正文关键词 $id"), AgentChatMessage("2", AgentMessageRole.ASSISTANT, "完成")
        )))
        assertEquals("first", store.listSessionSummaries("关键词 first").single().sessionId)
        assertTrue(store.deleteSession("first"))
        assertEquals("second", store.listSessions().single().sessionId)
        assertEquals("same", store.loadSession("second")?.projectId)
    }
}
