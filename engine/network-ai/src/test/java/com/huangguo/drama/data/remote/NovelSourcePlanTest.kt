package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.LlmModelConfig
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class NovelSourcePlanTest {
    private val server = MockWebServer()
    private val config = LlmModelConfig(baseUrl = server.url("/v1").toString(), apiKey = "test-only")
    private val generator = LlmScriptGenerator(HttpAdapterSupport(OkHttpClient())).apply {
        defaultBudgetGate = { _, _ -> }
    }
    private val project = DramaProject("book", "渡口", DramaGenre.GOD_OF_WAR, "")
    private val source = "  顾正言说：\"别走！\"\r\n他转身。  "
    private val plan = """{"episodes":[{"shots":[{"sourceIds":["S001","S002"],"visualPrompt":"侧面","dialogue":"虚构","narration":"改写","omitNarration":true}]}]}"""

    @After fun close() = server.shutdown()

    private suspend fun adapt(text: String = source, mode: ChapterScriptMode = ChapterScriptMode.LOCKED,
                              provider: String = "OPENAI_COMPATIBLE") = generator.adaptNovelChapterFaithfully(
        config.copy(providerKindId = provider), project, 1, "渡口", text, mode = mode
    )

    private fun reply(content: String, reason: String = "stop") = MockResponse().setBody(
        """{"choices":[{"finish_reason":"$reason","message":{"content":${JsonPrimitive(content)}}}]}"""
    )

    @Test fun onlyExplicitCreativeModeCanReplaceTheWords() = runTest {
        repeat(3) { server.enqueue(reply(plan)) }
        val locked = adapt()
        val shot = locked.shots.single()
        assertEquals("\"别走！\"", shot.dialogue)
        assertEquals("  顾正言说：\r\n他转身。  ", shot.narration)
        assertEquals(source, NovelSourcePassage.verifiedRanges(source, locked.shots)!!.single().text)
        assertNull(NovelSourcePassage.verifiedRanges(source, listOf(shot.copy(dialogue = "别走"))))
        assertNull(NovelSourcePassage.verifiedRanges(source.replace("转身", "离开"), locked.shots))
        val faithful = adapt(mode = ChapterScriptMode.FAITHFUL).shots.single()
        assertEquals(shot.dialogue, faithful.dialogue)
        assertEquals("", faithful.narration)
        val creative = adapt(mode = ChapterScriptMode.CREATIVE)
        assertEquals("虚构", creative.shots.single().dialogue)
        assertEquals("改写", creative.shots.single().narration)
        assertEquals(source, creative.episode.sourceNovelText)
        assertFalse(creative.storyMemorySummary.contains("虚构"))
    }

    @Test fun invalidReferencesNeverCommitOrTriggerContinuation() = runTest {
        val cases = listOf("", "\"S001\"", "\"S002\",\"S001\"", "\"S001\",\"S001\"", "\"S001\",\"S003\"", "\"S001\",\"S002\",\"S003\"")
        for (ids in cases) {
            server.enqueue(reply(plan.replace("\"S001\",\"S002\"", ids)))
            val checkpoint = ChapterCheckpoint(mutableMapOf())
            val error = runCatching { withContext(checkpoint) { adapt() } }.exceptionOrNull()
            assertTrue("$ids: $error", error is IllegalArgumentException)
            assertTrue(checkpoint.responses.isEmpty())
        }
        assertEquals(cases.size, server.requestCount)
    }

    @Test fun filterRefusalAndEmptyRepliesStopBeforeParsingOrRetrying() = runTest {
        val blocked = listOf(
            reply(plan, "content_filter") to "过滤",
            reply("", "content_filter") to "过滤",
            MockResponse().setBody("""{"choices":[{"message":{"refusal":"policy","content":${JsonPrimitive(plan)}},"finish_reason":"length"}]}""") to "拒绝",
            reply("抱歉，我无法完成此项请求。", "length") to "拒绝",
            reply("I cannot assist with this request.") to "拒绝",
            reply("") to "空内容",
            MockResponse().setResponseCode(429).setBody("""{"error":{"code":"content_policy_violation"}}""") to "过滤"
        )
        for ((index, case) in blocked.withIndex()) {
            server.enqueue(case.first)
            val error = runCatching { adapt() }.exceptionOrNull()
            assertTrue("$error", error is IllegalArgumentException && error.message.orEmpty().contains(case.second))
            assertEquals(index + 1, server.requestCount)
        }
    }

    @Test fun nativeProtocolsAndPartialStreamsKeepBlockSignals() = runTest {
        for ((provider, body) in listOf(
            "GEMINI" to """{"promptFeedback":{"blockReason":"SAFETY"}}""",
            "GEMINI" to """{"candidates":[{"finishReason":"PROHIBITED_CONTENT"}]}""",
            "ANTHROPIC" to """{"stop_reason":"refusal","content":[]}"""
        )) {
            server.enqueue(MockResponse().setBody(body))
            val error = runCatching { adapt(provider = provider) }.exceptionOrNull()
            assertTrue("$error", error is IllegalArgumentException && error.message.orEmpty().contains("停止写入"))
        }
        val partial = """data: {"choices":[{"delta":{"content":${JsonPrimitive(plan)}}}]}"""
        for (last in listOf(
            """{"choices":[{"delta":{"refusal":"declined"}}]}""",
            """{"choices":[{"finish_reason":"content_filter"}]}"""
        )) {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("$partial\n\ndata: $last\n\ndata: [DONE]\n\n"))
            assertTrue(runCatching { adapt() }.exceptionOrNull() is IllegalArgumentException)
        }
        assertEquals(5, server.requestCount)
    }

    @Test fun localDraftPreservesRepeatedNestedAndMultilineQuotesAcrossChunks() = runTest {
        val text = " \t" + "🌧“我说『不。』\n别走！”  「好。」\r\n".repeat(141) + "  尾声。  "
        val draft = adapt(text, ChapterScriptMode.LOCAL)
        assertFalse(draft.usedRemoteLlm)
        assertEquals(text, draft.episode.sourceNovelText)
        val ranges = NovelSourcePassage.verifiedRanges(text, draft.shots)!!
        assertEquals(text, ranges.joinToString("") { it.text })
        assertTrue(ranges.zipWithNext().all { (a, b) -> a.endExclusive == b.start })
        assertTrue(draft.shots.first().dialogue.startsWith("“我说『不。』\n别走！”"))
        assertEquals(0, server.requestCount)
    }

    @Test fun repeatedNarrationAndTrailingWhitespaceHaveDistinctPositions() = runTest {
        val text = "  落雨。落雨。\r\n天晴。  "
        val passages = NovelSourcePassage.segments(text)
        val first = adapt("落雨。天晴。", ChapterScriptMode.LOCAL).shots
        assertEquals(setOf(1), NovelSourcePassage.unmatchedNarration(passages, first))
        val episodes = generator.splitNovelIntoEpisodes(config.copy(apiKey = ""), project, text, 2)
        assertEquals(text, episodes.joinToString("") { it.episode.sourceNovelText })
        for (ep in episodes) assertNotNull(NovelSourcePassage.verifiedRanges(ep.episode.sourceNovelText, ep.shots))
    }

    @Test fun onlyProviderConfirmedTruncationCanRequestMore() = runTest {
        val broken = """{"episodes":[{"shots":[{"sourceIds":["S001"],"visualPrompt":"顾正言"},{"sourceIds":["S002"],"visualPrompt":"被打断"""
        server.enqueue(reply(broken))
        server.enqueue(reply(plan, "length"))
        repeat(2) { assertTrue(runCatching { adapt() }.isFailure) }
        assertEquals(2, server.requestCount)
    }

    @Test fun zeroWidthBlankLinesAreFoldedIntoNeighborsWithoutLosingSourceOffsets() {
        val text = "\u200b\n「欢迎光临。」\n\u200b\n正在清理桌子。\n\u200b\n\u200b\n店长走了进来。\n\u200b\n"
        val passages = NovelSourcePassage.segments(text)
        assertTrue(passages.isNotEmpty())
        assertTrue(passages.none { p -> p.text.all { it.isWhitespace() || it.code == 0x200B } })
        assertEquals(text, passages.joinToString("") { it.text })
        assertEquals(0, passages.first().start)
        assertEquals(text.length, passages.last().endExclusive)
        passages.zipWithNext().forEach { (a, b) -> assertEquals(a.endExclusive, b.start) }

        val locked = NovelSourcePlan(text, ChapterScriptMode.LOCKED, 10, 0, false)
        assertTrue(locked.prompt.contains("店长走了进来。"))
        assertTrue(locked.instructions.contains("不要输出 bubbles"))
        val shots = passages.indices.map { i ->
            GeneratedShotItem(
                visualPrompt = "画面${i + 1}",
                sourceIds = listOf("S" + (i + 1).toString().padStart(3, '0')),
                dialogue = "虚构",
                narration = "改写"
            )
        }
        val bound = locked.bind(
            ChapterResponse(
                GeneratedStoryboardBundle(episodes = listOf(GeneratedEpisodeItem(episodeNumber = 10, shots = shots))),
                false
            )
        )
        val domainShots = bound.bundle.episodes.single().shots.mapIndexed { idx, s ->
            com.huangguo.drama.domain.model.StoryboardShot(
                id = "sh$idx",
                episodeId = "ep1",
                projectId = project.id,
                shotIndex = idx + 1,
                visualPrompt = s.visualPrompt,
                dialogue = s.dialogue,
                narration = s.narration
            )
        }
        val verified = NovelSourcePassage.verifiedRanges(text, domainShots)
        assertNotNull(verified)
        assertEquals(text, verified!!.joinToString("") { it.text })
    }

    @Test fun boundaryRepeatedPreviousIdIsDroppedWithoutSwallowingNewPassages() {
        val text = "第一句。\n第二句。\n第三句。"
        val toon = NovelSourcePlan(text, ChapterScriptMode.TOPTOON_VISUAL, 10, 4800, false)
        val response = ChapterResponse(
            GeneratedStoryboardBundle(
                episodes = listOf(
                    GeneratedEpisodeItem(
                        episodeNumber = 10,
                        shots = listOf(
                            GeneratedShotItem(visualPrompt = "镜1", sourceIds = listOf("S001")),
                            GeneratedShotItem(visualPrompt = "镜2", sourceIds = listOf("S001", "S002"), dialogue = "二", narration = "旁2"),
                            GeneratedShotItem(visualPrompt = "镜3", sourceIds = listOf("S002"), dialogue = "", narration = ""),
                            GeneratedShotItem(visualPrompt = "镜4", sourceIds = listOf("S002", "S003"))
                        )
                    )
                )
            ),
            truncated = false
        )
        val bound = toon.bind(response).bundle.episodes.single().shots
        assertEquals(listOf(listOf("S001"), listOf("S002"), emptyList<String>(), listOf("S003")), bound.map { it.sourceIds })
        assertEquals("二", bound[1].dialogue)
        assertEquals("旁2", bound[1].narration)

        // 跳过未消费的新编号仍然报错
        val skipped = response.copy(
            bundle = GeneratedStoryboardBundle(
                episodes = listOf(
                    GeneratedEpisodeItem(
                        episodeNumber = 10,
                        shots = listOf(GeneratedShotItem(visualPrompt = "跳段", sourceIds = listOf("S001", "S003")))
                    )
                )
            )
        )
        assertTrue(runCatching { toon.bind(skipped) }.isFailure)

        // 非顶通模式下整镜都只是已消费编号，不允许悄悄变成空绑定
        val locked = NovelSourcePlan(text, ChapterScriptMode.LOCKED, 10, 0, false)
        val lockedDup = response.copy(
            bundle = GeneratedStoryboardBundle(
                episodes = listOf(
                    GeneratedEpisodeItem(
                        episodeNumber = 10,
                        shots = listOf(
                            GeneratedShotItem(visualPrompt = "镜1", sourceIds = listOf("S001")),
                            GeneratedShotItem(visualPrompt = "镜2", sourceIds = listOf("S001"))
                        )
                    )
                )
            )
        )
        assertTrue(runCatching { locked.bind(lockedDup) }.isFailure)
    }

    @Test fun legacyPaidCheckpointRemainsAvailableAndBlocksNewCharge() = runTest {
        val old = ChapterResponse(GeneratedStoryboardBundle(episodes = listOf(GeneratedEpisodeItem(
            shots = listOf(GeneratedShotItem(visualPrompt = "雨", narration = "旧版改写"))
        ))), false)
        val checkpoint = ChapterCheckpoint(mutableMapOf("old-request" to old))
        val error = runCatching { withContext(checkpoint) { adapt() } }.exceptionOrNull()
        assertTrue(error is BudgetExceededException)
        assertEquals(old, checkpoint.responses["old-request"])
        assertEquals(0, server.requestCount)
    }
}
