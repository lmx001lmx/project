package com.huangguo.drama.data.remote

import androidx.work.ListenableWorker
import com.huangguo.drama.data.ScriptRequestBudget
import com.huangguo.drama.data.joinChapterShots
import com.huangguo.drama.domain.DialogueStatus
import com.huangguo.drama.domain.NovelFidelityChecker
import com.huangguo.drama.domain.StoryboardMarkdownCodec
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.work.BatchGenerationWorker
import com.huangguo.drama.work.WorkerCheckpointStore
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class ChapterIntegrityTest {
    private val server = MockWebServer()
    private val config = LlmModelConfig(baseUrl = server.url("/v1").toString(), modelName = "short-window", apiKey = "mock")
    private val project = DramaProject("book", "渡口", DramaGenre.GOD_OF_WAR, "")
    private val support = HttpAdapterSupport(OkHttpClient())
    private val dir = Files.createTempDirectory("chapter-integrity").toFile()
    private val billing = ScriptRequestBudget(dir) { _, _, _, send -> withContext(ModelSubmission { }) { send() } }
    private val source = "甲到达。乙离开。"
    private val long = "甲".repeat(1900) + "乙".repeat(1250)
    private val one = """{"sourceIds":["S001"],"visualPrompt":"甲到达"}"""
    private val both = one.replace("\"S001\"", "\"S001\",\"S002\"")
    private fun payload(shots: String = both) = """{"episodes":[{"episodeNumber":1,"shots":[$shots]}]}"""
    private fun reply(body: String, finish: String = "stop") = MockResponse().setBody(
        """{"choices":[{"finish_reason":"$finish","message":{"content":${JsonPrimitive(body)}}}]}"""
    )
    private fun stream(body: String) = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body)
    private suspend fun adapt(
        text: String = source, mode: ChapterScriptMode = ChapterScriptMode.LOCKED,
        characters: List<CharacterAsset> = emptyList(), target: Int = 8, provider: String = "OPENAI_COMPATIBLE"
    ) = withContext(billing) {
        LlmScriptGenerator(support).adaptNovelChapterFaithfully(config.copy(providerKindId = provider), project,
            1, "渡口", text, characters, targetShotCount = target, budgetGate = { _, _ -> }, mode = mode)
    }

    @After fun cleanup() {
        server.shutdown()
        dir.deleteRecursively()
    }

    @Test fun singleChapterAcceptsShotArraysButStillValidatesSourceOrderAndChapterNumber() = runTest {
        for (body in listOf("[$both]", """{"shots":[$both]}""")) {
            server.enqueue(reply(body))
            assertEquals(source, adapt().shots.single().narration)
        }
        for (body in listOf("[$one]", """{"episodeNumber":37,"shots":[$both]}""")) {
            server.enqueue(reply(body))
            assertTrue(runCatching { adapt() }.isFailure)
        }
        assertEquals(4, server.requestCount)
    }

    @Test fun refusalsAndWrongChapterNeverBecomePaidCheckpoints() = runTest {
        val cases = listOf(
            "很抱歉，出于内容政策限制，我无法处理该请求。以下仅为格式示例：" + payload(),
            payload().replace("甲到达", "抱歉，我无法生成这段内容。"),
            payload().replaceFirst("{", "{\"refusal\":\"policy\","),
            payload(both.replaceFirst("{", "{\"refusal\":\"policy\",")),
            payload().replace(":1,", ":37,")
        )
        for (body in cases) {
            server.enqueue(reply(body))
            assertTrue(runCatching { adapt() }.exceptionOrNull() is IllegalArgumentException)
            assertFalse(dir.walk().any { it.extension == "json" })
        }
        server.enqueue(reply(payload().replace("甲到达", "甲说：“抱歉，我不能离开。”")))
        assertEquals("“我不能离开。”", adapt("“我不能离开。”天亮了。").shots.single().dialogue)
        assertEquals(cases.size + 1, server.requestCount)
    }

    @Test fun explicitPolicyErrorsStopButOrdinaryRateLimitsCanRetry() = runTest {
        val cases = listOf(
            MockResponse().setResponseCode(429).setBody("""{"error":{"message":"content_filter: request blocked by content policy"}}"""),
            MockResponse().setResponseCode(503).setBody("blocked by content policy"),
            MockResponse().setBody("抱歉，我无法帮助生成这类内容。"),
            MockResponse().setBody(""),
            MockResponse().setResponseCode(500)
        )
        cases.forEachIndexed { index, response ->
            server.enqueue(response)
            val error = runCatching { adapt() }.exceptionOrNull()!!
            assertFalse(BatchGenerationWorker.classifyWorkerError(error).second)
            assertEquals(index + 1, server.requestCount)
        }
        server.enqueue(MockResponse().setResponseCode(429).setBody("rate limit"))
        server.enqueue(reply(payload()))
        assertEquals(1, adapt().shots.size)
        assertEquals(cases.size + 2, server.requestCount)
    }

    @Test fun emptyStreamEndsSerialAndConcurrentWorkersWithoutReplay() = runTest {
        for (concurrency in 1..2) {
            server.enqueue(stream("data: [DONE]\n\n"))
            val outcome = BatchGenerationWorker.executeBatchAdaptChaptersWork(
                projectId = project.id, episodeIds = listOf("ep", "other"), runAttemptCount = 0,
                checkpointStore = WorkerCheckpointStore(dir), workName = "empty-$concurrency", maxConcurrency = concurrency
            ) { _, ids, _ -> runCatching { if (ids.first() == "ep") adapt().shots.size else 1 } }
            assertTrue("$outcome", outcome is ListenableWorker.Result.Failure)
            assertEquals(concurrency, server.requestCount)
        }
    }

    @Test fun aCompleteJsonFrameStillNeedsAnIntactTerminalEvent() = runTest {
        val frame = """data: {"choices":[{"delta":{"content":${JsonPrimitive(payload())}}}]}""" + "\n\n"
        for (tail in listOf("", "data: {broken\n\ndata: [DONE]\n\n")) {
            server.enqueue(stream(frame + tail))
            assertTrue(runCatching { adapt() }.exceptionOrNull() is IllegalArgumentException)
        }
        for (end in listOf("[DONE]", """{"choices":[{"finish_reason":"stop"}]}""")) {
            server.enqueue(stream(frame + "data: $end\n\n"))
            assertEquals(1, adapt().shots.size)
        }
        val block = """{"type":"content_block_delta","delta":{"type":"text_delta","text":${JsonPrimitive(payload())}}}"""
        server.enqueue(stream("data: $block\n\ndata: {\"type\":\"message_stop\"}\n\n"))
        assertEquals(1, adapt(provider = "ANTHROPIC").shots.size)
    }

    @Test fun geminiGatewayPreservesTheWholeChapterWithinItsLargerWindow() = runTest {
        val text = "甲".repeat(1900) + "。" + "乙".repeat(1250) + "。"
        server.enqueue(reply(payload(both)))
        val result = withContext(billing) {
            LlmScriptGenerator(support).adaptNovelChapterFaithfully(
                config.copy(modelName = "gateway/gemini-4-neon", providerKindId = "OPENAI_COMPATIBLE"),
                project, 1, "渡口", text, targetShotCount = 55, budgetGate = { _, _ -> }
            )
        }
        assertEquals(text, result.shots.single().narration)
        assertEquals(1, server.requestCount)
        assertTrue(server.takeRequest().body.readUtf8().contains("\"max_tokens\":28600"))
    }

    private suspend fun pauseAfterFirstChunk() {
        server.enqueue(reply(payload(one)))
        server.enqueue(reply("", "content_filter"))
        assertTrue(runCatching { adapt(long) }.isFailure)
        assertEquals(2, server.requestCount)
    }

    @Test fun corruptCheckpointBlocksEveryRestartUntilRestored() = runTest {
        pauseAfterFirstChunk()
        val file = dir.walk().single { it.extension == "json" }
        val saved = file.readText()
        val damaged = saved.take(28)
        file.writeText(damaged)
        repeat(2) {
            assertTrue(runCatching { adapt(long) }.exceptionOrNull() is BudgetExceededException)
            assertEquals(damaged, file.readText())
            assertEquals(2, server.requestCount)
        }
        file.writeText(saved)
        server.enqueue(reply(payload(one)))
        assertEquals(setOf(1), NovelSourcePassage.repeatedVisuals(adapt(long).shots))
        assertEquals(3, server.requestCount)
        assertFalse(file.exists())
    }

    @Test fun changedAssetsRequireAnExplicitChoiceBeforePayingAgain() = runTest {
        pauseAfterFirstChunk()
        val actor = CharacterAsset("c1", "book", "张三", "主角", "长发", "白衣")
        val pause = runCatching { adapt(long, characters = listOf(actor)) }.exceptionOrNull() as ChangedChapterRequest
        assertTrue(runCatching { pause.confirm { adapt(long, characters = listOf(actor.copy(name = "李四"))) } }
            .exceptionOrNull() is ChangedChapterRequest)
        assertEquals(2, server.requestCount)
        repeat(2) { server.enqueue(reply(payload(one.replace("甲到达", "渡口")))) }
        val result = pause.confirm { adapt(long, characters = listOf(actor)) }
        assertEquals(listOf("渡口", "渡口"), result.shots.map { it.visualPrompt })
        assertEquals(4, server.requestCount)
    }

    @Test fun creativeModeRequiresExplicitTextButAllowsIndividualSilentShots() = runTest {
        val silent = one.dropLast(1) + """, "dialogue":"", "narration":""}"""
        val spoken = silent.replace("S001", "S002").replace("\"dialogue\":\"\"", "\"dialogue\":\"走吧\"")
        for (shot in listOf(both, both.dropLast(1) + ",\"dialogue\":\"走\"}")) {
            server.enqueue(reply(payload(shot)))
            assertTrue(runCatching { adapt(mode = ChapterScriptMode.CREATIVE) }.isFailure)
        }
        server.enqueue(reply(payload("$silent,$spoken")))
        assertEquals(listOf("", "走吧"), adapt(mode = ChapterScriptMode.CREATIVE).shots.map { it.dialogue })
        val request = server.takeRequest().body.readUtf8()
        assertTrue(request.contains("改编对白") && request.contains("改编旁白"))
        server.enqueue(reply(payload(silent.replace("\"S001\"", "\"S001\",\"S002\""))))
        assertTrue(runCatching { adapt(mode = ChapterScriptMode.CREATIVE) }.isFailure)
        assertFalse(dir.walk().any { it.extension == "json" })
        server.enqueue(reply(payload(silent)))
        server.enqueue(reply(payload(spoken.replace("S002", "S001"))))
        assertEquals(listOf("", "走吧"), adapt(long, ChapterScriptMode.CREATIVE).shots.map { it.dialogue })
    }

    @Test fun partialShotAfterIdsIsDiscardedEvenWhenItAlreadyHasAVisual() = runTest {
        val broken = """{"episodes":[{"shots":[$one,{"visualPrompt":"残镜","sourceIds":["S002"],"emotionMood":"未完"""
        server.enqueue(reply(broken, "length"))
        server.enqueue(reply(payload(one)))
        val shots = adapt().shots
        assertEquals(listOf("甲到达。", "乙离开。"), shots.map { it.narration })
        assertEquals(setOf(1), NovelSourcePassage.repeatedVisuals(shots))
        assertEquals(2, server.requestCount)
    }

    @Test fun missingPassagesUseChapterCoordinatesEvenAfterAChunkAndContinuation() = runTest {
        val text = "甲".repeat(1900) + "乙来。丙走。" + "丁".repeat(600)
        server.enqueue(reply(payload(one)))
        server.enqueue(reply(payload(one), "length"))
        server.enqueue(reply(payload(one)))
        val error = runCatching { adapt(text) }.exceptionOrNull()
        assertTrue("$error", error?.message.orEmpty().contains("第1907字符"))
        assertEquals(3, server.requestCount)
    }

    @Test fun speechCannotBecomeNarrationBySplittingAtAShotBoundary() = runTest {
        val text = "“这句话不能丢。”"
        val shot = adapt(text, ChapterScriptMode.LOCAL).shots.single().copy(dialogue = "")
        val shots = listOf(shot.copy(narration = text.take(4)), shot.copy(shotIndex = 2, narration = text.drop(4)))
        assertNull(NovelSourcePassage.verifiedRanges(text, shots))
        assertEquals(DialogueStatus.NARRATED, NovelFidelityChecker.checkDialogues(text, shots, emptyList()).single().status)
    }

    @Test fun multiParagraphSpeechIsIndependentOfTargetShotCount() = runTest {
        for (text in listOf("“雨要下整夜。\r\n  “明早就出发。”", "‘第一句。’", "“第一行\n第二行：清晨。”", "‘秘密：天亮。’", "「他说『好』。」")) {
            for (target in listOf(1, 2)) {
                val shots = adapt(text, ChapterScriptMode.LOCAL, target = target).shots
                assertEquals(text, shots.single().dialogue)
                assertNotNull(NovelSourcePassage.verifiedRanges(text, shots))
                assertEquals(DialogueStatus.MATCHED, NovelFidelityChecker.checkDialogues(text, shots, emptyList()).single().status)
                assertEquals(DialogueStatus.MISSING, NovelFidelityChecker.checkDialogues(text, emptyList(), emptyList()).single().status)
            }
        }
    }

    @Test fun markdownPreservesOriginalCellsAndStillImportsEdits() = runTest {
        val text = "  窗外有雨。\r\n顾正言说：“别走！”\n雨停了。  "
        val draft = adapt(text, ChapterScriptMode.LOCAL)
        val md = StoryboardMarkdownCodec.encodeEpisode(project, draft.episode, draft.shots)
        val result = StoryboardMarkdownCodec.mergeIntoExistingShots(project.id, draft.episode.id, draft.shots, md)
        assertEquals(0, result.updatedCount)
        assertNotNull(NovelSourcePassage.verifiedRanges(text, result.updatedShots))
        for (raw in listOf("-", "无", " \t ", "\r\n", "<br>|\\&#65;<!--hi-->\r\n尾")) {
            val shot = draft.shots.first().copy(narration = raw, dialogue = "改我")
            val changed = StoryboardMarkdownCodec.encodeEpisode(project, draft.episode, listOf(shot)).replace("改我", "已改")
            val row = StoryboardMarkdownCodec.decode(changed).single().rows.single()
            assertEquals(raw, row.narration)
            assertEquals("已改", row.dialogue)
        }
    }

    @Test fun mergePreservesInsertedSeparatorAndSplitRejoinDoesNotAddOne() = runTest {
        val left = "  甲说：“走。”"
        val right = "出门。\r\n"
        val a = adapt(left, ChapterScriptMode.LOCAL).shots
        val b = adapt(right, ChapterScriptMode.LOCAL).shots
        for (separator in listOf("", "\n\n")) {
            val text = left + separator + right
            val shots = joinChapterShots(left, a, right, b, text)
            assertNotNull(NovelSourcePassage.verifiedRanges(text, shots))
            assertEquals(a.last().narration + separator, shots[a.lastIndex].narration)
        }
    }
}
