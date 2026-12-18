package com.huangguo.drama.agent

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentContextCompactorTest {

    @Test
    fun estimateChars_countsContentReasoningAndAllToolFieldsAccurately() {
        assertEquals(0, AgentContextCompactor.estimateChars(emptyList()))

        val inv1 = AgentToolInvocation(
            id = "call_1",
            toolName = "import_novel_text",
            displayTitle = "导入原著小说",
            argumentsJson = """{"title":"雪夜孤城"}""",
            status = ToolCallStatus.SUCCEEDED,
            summary = "导入完成",
            payloadJson = """{"project_id":"p1"}"""
        )
        val inv2 = AgentToolInvocation(
            id = "call_2",
            toolName = "build_story_bible",
            displayTitle = "构建故事圣经",
            argumentsJson = """{"project_id":"p1"}""",
            status = ToolCallStatus.SUCCEEDED,
            summary = "提取3名角色",
            payloadJson = """{"total_characters":3}"""
        )
        val msg = AgentChatMessage(
            id = "m1",
            role = AgentMessageRole.ASSISTANT,
            content = "开始制作",
            reasoningContent = "先导入再提取圣经",
            toolInvocations = listOf(inv1, inv2)
        )

        val expected = msg.content.length +
            msg.reasoningContent.length +
            inv1.argumentsJson.length + inv1.summary.length + inv1.payloadJson.length +
            inv2.argumentsJson.length + inv2.summary.length + inv2.payloadJson.length

        assertEquals(expected, AgentContextCompactor.estimateChars(listOf(msg)))
    }

    @Test
    fun shortConversation_doesNotTriggerCompaction() {
        val messages = listOf(
            AgentChatMessage(
                id = "u1",
                role = AgentMessageRole.USER,
                content = "请把《雪夜孤城》第一章改拍成 16:9 电影短片。",
                createdAtMs = 1_000L
            ),
            AgentChatMessage(
                id = "a1",
                role = AgentMessageRole.ASSISTANT,
                content = "好的，我先导入原著并提取故事圣经。",
                toolInvocations = listOf(
                    AgentToolInvocation(
                        id = "tc1",
                        toolName = "import_novel_text",
                        displayTitle = "导入原著",
                        argumentsJson = """{"title":"雪夜孤城"}""",
                        status = ToolCallStatus.SUCCEEDED,
                        summary = "已导入《雪夜孤城》共 3 章",
                        payloadJson = """{"project_id":"proj_1","project_title":"雪夜孤城","chapter_count":3}"""
                    )
                ),
                createdAtMs = 2_000L
            ),
            AgentChatMessage(
                id = "a2",
                role = AgentMessageRole.ASSISTANT,
                content = "原著已导入完成，正在生成角色定妆照。",
                createdAtMs = 3_000L
            )
        )

        assertFalse(AgentContextCompactor.needsCompaction(messages))

        val result = AgentContextCompactor.compact(messages, projectTitle = "雪夜孤城")
        assertEquals(messages, result.messages)
        assertEquals(0, result.compactedCount)
        assertEquals(result.estimatedCharsBefore, result.estimatedCharsAfter)
        assertEquals("", result.summaryMessage)
    }

    @Test
    fun strictBudgetStripsNativeReplayWithoutDeletingRecentTextToolsOrArtifacts() {
        for (provider in listOf(AgentProviderKind.GEMINI, AgentProviderKind.ANTHROPIC)) {
            val replay = AgentNativeReplay(provider, listOf(buildJsonObject {
                put("signature", "s".repeat(16_000))
            }))
            val recentUser = AgentChatMessage("recent_user", AgentMessageRole.USER, "导出第一章并保留产物路径")
            val recentTurn = AgentChatMessage(
                id = "recent_export",
                role = AgentMessageRole.ASSISTANT,
                content = "第一章已经导出，下一步检查排版。",
                reasoningContent = "已检查所有页面。",
                nativeReplay = replay,
                toolInvocations = listOf(AgentToolInvocation(
                    id = "export_1", toolName = "export_comic", displayTitle = "导出漫画",
                    argumentsJson = """{"chapter_id":"chapter_1","format":"pdf"}""",
                    status = ToolCallStatus.SUCCEEDED,
                    summary = "第一章导出成功",
                    payloadJson = """{"exported_pdf_path":"/books/chapter_1/comic.pdf"}""",
                    artifactPaths = listOf("/books/chapter_1/comic.pdf")
                )),
                artifactPaths = listOf("/books/chapter_1/comic.pdf")
            )
            val history = listOf(
                AgentChatMessage("old_user", AgentMessageRole.USER, "请制作漫画。" + "早期原文".repeat(2_000)),
                AgentChatMessage("old_assistant", AgentMessageRole.ASSISTANT, "已建立项目。" + "历史说明".repeat(2_000)),
                recentUser, recentTurn
            )
            val result = AgentContextCompactor.compact(history, "雪夜孤城",
                CompactionConfig(maxTotalChars = 6_000, preserveRecentMessages = 2, maxCompactedDigestChars = 1_000))

            assertEquals(2, result.compactedCount)
            assertTrue(result.messages.first().content.startsWith(AgentContextCompactor.SUMMARY_HEADER))
            assertTrue(result.estimatedCharsAfter <= 6_000)
            assertEquals(recentUser, result.messages.first { it.id == recentUser.id })
            assertEquals(recentTurn.copy(nativeReplay = null), result.messages.first { it.id == recentTurn.id })
            assertEquals(replay, history.last().nativeReplay)

            val unchanged = AgentContextCompactor.compact(listOf(recentUser, recentTurn),
                config = CompactionConfig(maxTotalChars = 240_000))
            assertEquals(listOf(recentUser, recentTurn), unchanged.messages)
        }
    }

    @Test
    fun longConversation_compactsOlderHistoryPreservingRecentMessagesAndKeyFacts() {
        val filler = "原著细节与分镜调度说明。".repeat(30)
        val messages = mutableListOf<AgentChatMessage>()

        // 较早历史：用户核心需求、建项目、建角色、审批、失败教训、成片路径
        messages.add(
            AgentChatMessage(
                id = "m_user_goal",
                role = AgentMessageRole.USER,
                content = "请100%忠实原著改编《长夜行》，坚持16:9真人写实电影感，不要魔改对白。$filler",
                createdAtMs = 1_000L
            )
        )
        messages.add(
            AgentChatMessage(
                id = "m_import",
                role = AgentMessageRole.ASSISTANT,
                content = "已开始导入原著并构建故事圣经。$filler",
                toolInvocations = listOf(
                    AgentToolInvocation(
                        id = "tc_import",
                        toolName = "import_novel_text",
                        displayTitle = "导入原著小说",
                        argumentsJson = """{"title":"长夜行"}""",
                        status = ToolCallStatus.SUCCEEDED,
                        summary = "已导入《长夜行》共12章",
                        payloadJson = """{"project_id":"proj_night_01","project_title":"长夜行","chapter_count":12}"""
                    ),
                    AgentToolInvocation(
                        id = "tc_bible",
                        toolName = "build_story_bible",
                        displayTitle = "提取故事圣经",
                        argumentsJson = """{"project_id":"proj_night_01"}""",
                        status = ToolCallStatus.SUCCEEDED,
                        summary = "提取核心角色：林砚、沈青",
                        payloadJson = """{"project_id":"proj_night_01","characters":[{"name":"林砚"},{"name":"沈青"}]}"""
                    )
                ),
                createdAtMs = 2_000L
            )
        )
        messages.add(
            AgentChatMessage(
                id = "m_approval_user",
                role = AgentMessageRole.USER,
                content = "我已确认角色定妆照通过，林砚的风衣质感很好，请继续推进第1章。$filler",
                createdAtMs = 3_000L
            )
        )
        messages.add(
            AgentChatMessage(
                id = "m_failed_video",
                role = AgentMessageRole.ASSISTANT,
                content = "第1章首次视频渲染触发限流，已准备重试。$filler",
                toolInvocations = listOf(
                    AgentToolInvocation(
                        id = "tc_fail",
                        toolName = "generate_chapter_videos",
                        displayTitle = "渲染章节视频",
                        argumentsJson = """{"episode_id":"ep_01","chapter_number":1}""",
                        status = ToolCallStatus.FAILED,
                        summary = "可灵接口超时，需降低并发后重试",
                        payloadJson = """{"error":"upstream timeout 504","episode_id":"ep_01","chapter_number":1}"""
                    )
                ),
                createdAtMs = 4_000L
            )
        )
        messages.add(
            AgentChatMessage(
                id = "m_ep1_done",
                role = AgentMessageRole.ASSISTANT,
                content = "第1章成片已合成完成。$filler",
                artifactPaths = listOf("/storage/drama/proj_night_01/ep01_final.mp4", "/storage/drama/proj_night_01/ep01_poster.png"),
                toolInvocations = listOf(
                    AgentToolInvocation(
                        id = "tc_compose_1",
                        toolName = "compose_chapter_video",
                        displayTitle = "合成章节电影",
                        argumentsJson = """{"episode_id":"ep_01","chapter_number":1}""",
                        status = ToolCallStatus.SUCCEEDED,
                        summary = "第1章 16:9 成片导出成功",
                        payloadJson = """{"episode_id":"ep_01","chapter_number":1,"chapter_title":"雪夜启程","output_path":"/storage/drama/proj_night_01/ep01_final.mp4"}""",
                        artifactPaths = listOf("/storage/drama/proj_night_01/ep01_final.mp4")
                    )
                ),
                createdAtMs = 5_000L
            )
        )

        // 追加多轮中间历史，撑大上下文
        for (round in 2..6) {
            messages.add(
                AgentChatMessage(
                    id = "m_mid_u_$round",
                    role = AgentMessageRole.USER,
                    content = "继续制作第 $round 章，保持画面连贯。$filler",
                    createdAtMs = 5_000L + round * 100L
                )
            )
            messages.add(
                AgentChatMessage(
                    id = "m_mid_a_$round",
                    role = AgentMessageRole.ASSISTANT,
                    content = "正在处理第 $round 章分镜与首帧。$filler",
                    toolInvocations = listOf(
                        AgentToolInvocation(
                            id = "tc_mid_$round",
                            toolName = "adapt_chapter_storyboard",
                            displayTitle = "改编章节分镜",
                            argumentsJson = """{"chapter_number":$round}""",
                            status = ToolCallStatus.SUCCEEDED,
                            summary = "第${round}章分镜改编完成",
                            payloadJson = """{"episode_id":"ep_0$round","chapter_number":$round}"""
                        )
                    ),
                    createdAtMs = 5_050L + round * 100L
                )
            )
        }

        // 最近 4 条消息（应完整保留）
        val recentMessages = listOf(
            AgentChatMessage(
                id = "m_recent_1",
                role = AgentMessageRole.USER,
                content = "现在开始第7章的分镜改编与忠实度核验。",
                createdAtMs = 20_000L
            ),
            AgentChatMessage(
                id = "m_recent_2",
                role = AgentMessageRole.ASSISTANT,
                content = "正在调用第7章分镜工具。",
                toolInvocations = listOf(
                    AgentToolInvocation(
                        id = "tc_recent_7",
                        toolName = "adapt_chapter_storyboard",
                        displayTitle = "改编章节分镜",
                        argumentsJson = """{"chapter_number":7}""",
                        status = ToolCallStatus.SUCCEEDED,
                        summary = "第7章分镜共18镜",
                        payloadJson = """{"episode_id":"ep_07","chapter_number":7,"shots":18}"""
                    )
                ),
                createdAtMs = 21_000L
            ),
            AgentChatMessage(
                id = "m_recent_3",
                role = AgentMessageRole.USER,
                content = "第7章分镜没问题，开始渲染视频吧。",
                createdAtMs = 22_000L
            ),
            AgentChatMessage(
                id = "m_recent_4",
                role = AgentMessageRole.ASSISTANT,
                content = "已启动第7章视频渲染流水线。",
                createdAtMs = 23_000L
            )
        )
        messages.addAll(recentMessages)

        val config = CompactionConfig(
            maxTotalChars = 3_000,
            preserveRecentMessages = 4,
            maxSingleToolSummaryChars = 800,
            maxCompactedDigestChars = 1_800
        )

        assertTrue(AgentContextCompactor.needsCompaction(messages, config))

        val result = AgentContextCompactor.compact(
            messages = messages,
            projectTitle = "长夜行",
            config = config
        )

        assertTrue(result.compactedCount > 0)
        assertTrue(result.estimatedCharsAfter <= config.maxTotalChars)
        assertTrue(result.estimatedCharsAfter < result.estimatedCharsBefore)
        assertTrue(result.summaryMessage.isNotBlank())

        // 第一条应为 SYSTEM 结构化摘要
        val digestMsg = result.messages.first()
        assertEquals(AgentMessageRole.SYSTEM, digestMsg.role)
        assertEquals(result.summaryMessage, digestMsg.content)

        // 校验摘要保留了核心需求、项目/角色/章节/成片路径、审批决定与失败教训
        assertTrue(digestMsg.content.contains("长夜行"))
        assertTrue(digestMsg.content.contains("proj_night_01"))
        assertTrue(digestMsg.content.contains("林砚"))
        assertTrue(digestMsg.content.contains("沈青"))
        assertTrue(digestMsg.content.contains("/storage/drama/proj_night_01/ep01_final.mp4"))
        assertTrue(digestMsg.content.contains("定妆照通过"))
        assertTrue(digestMsg.content.contains("upstream timeout 504") || digestMsg.content.contains("超时"))

        // 校验最近 4 条消息完整保留且工具调用关联未被破坏
        val retainedTail = result.messages.takeLast(4)
        assertEquals(recentMessages.map { it.id }, retainedTail.map { it.id })
        assertEquals(1, retainedTail[1].toolInvocations.size)
        assertEquals("tc_recent_7", retainedTail[1].toolInvocations.first().id)
    }

    @Test
    fun oversizedToolResult_isSafelyTruncatedPreservingHeadTailAndMarker() {
        val hugeMiddle = "A".repeat(4_000)
        val hugePayload = """{"status":"ok","project_id":"proj_big","shots":"$hugeMiddle","final_video_path":"/tmp/final_movie.mp4"}"""
        val hugeSummary = "分镜生成完成开头信息-" + "详".repeat(2_000) + "-结尾成片校验通过"

        val messages = listOf(
            AgentChatMessage(
                id = "u1",
                role = AgentMessageRole.USER,
                content = "导出完整分镜与视频"
            ),
            AgentChatMessage(
                id = "a1",
                role = AgentMessageRole.ASSISTANT,
                content = "工具执行完成",
                toolInvocations = listOf(
                    AgentToolInvocation(
                        id = "tc_big",
                        toolName = "compose_chapter_video",
                        displayTitle = "合成章节视频",
                        argumentsJson = """{"episode_id":"ep_1"}""",
                        status = ToolCallStatus.SUCCEEDED,
                        summary = hugeSummary,
                        payloadJson = hugePayload
                    )
                )
            )
        )

        val config = CompactionConfig(
            maxTotalChars = 48_000,
            preserveRecentMessages = 0,
            maxSingleToolSummaryChars = 400,
            maxCompactedDigestChars = 2_000
        )

        assertTrue(AgentContextCompactor.needsCompaction(messages, config))

        val result = AgentContextCompactor.compact(messages, config = config)
        // 总字符数未超上限，仅截断超大工具结果，不折叠历史
        assertEquals(0, result.compactedCount)
        assertEquals("", result.summaryMessage)
        assertTrue(result.estimatedCharsAfter < result.estimatedCharsBefore)

        val truncatedInv = result.messages[1].toolInvocations.first()
        assertTrue(truncatedInv.payloadJson.length <= config.maxSingleToolSummaryChars)
        assertTrue(truncatedInv.summary.length <= config.maxSingleToolSummaryChars)
        assertTrue(truncatedInv.payloadJson.contains(AgentContextCompactor.TRUNCATED_MARKER))
        assertTrue(truncatedInv.summary.contains(AgentContextCompactor.TRUNCATED_MARKER))
        // 保留头尾关键字段
        assertTrue(truncatedInv.payloadJson.startsWith("""{"status":"ok","project_id":"proj_big""""))
        assertTrue(truncatedInv.payloadJson.endsWith("""/tmp/final_movie.mp4"}"""))
        assertTrue(truncatedInv.summary.startsWith("分镜生成完成开头信息"))
        assertTrue(truncatedInv.summary.endsWith("结尾成片校验通过"))
    }

    @Test
    fun compaction_isIdempotentAndSupportsMultiRoundReentrancy() {
        val padding = "长篇小说场景描写与镜头推进记录。".repeat(25)
        val initialMessages = (1..14).map { idx ->
            if (idx % 2 == 1) {
                AgentChatMessage(
                    id = "u_$idx",
                    role = AgentMessageRole.USER,
                    content = "第 $idx 轮指令：请忠实原著制作第 $idx 场戏。$padding",
                    createdAtMs = idx * 1_000L
                )
            } else {
                AgentChatMessage(
                    id = "a_$idx",
                    role = AgentMessageRole.ASSISTANT,
                    content = "第 $idx 轮已完成。$padding",
                    artifactPaths = if (idx == 2) listOf("/storage/ep01_v1.mp4") else emptyList(),
                    createdAtMs = idx * 1_000L
                )
            }
        }

        val config = CompactionConfig(
            maxTotalChars = 3_200,
            preserveRecentMessages = 4,
            maxSingleToolSummaryChars = 600,
            maxCompactedDigestChars = 1_200
        )

        // 第一轮压缩
        val round1 = AgentContextCompactor.compact(initialMessages, projectTitle = "山海旧事", config = config)
        assertTrue(round1.compactedCount > 0)
        assertTrue(round1.estimatedCharsAfter <= config.maxTotalChars)
        assertTrue(round1.summaryMessage.contains("/storage/ep01_v1.mp4"))

        // 幂等校验：立刻再次压缩应无任何变化
        assertFalse(AgentContextCompactor.needsCompaction(round1.messages, config))
        val idempotent = AgentContextCompactor.compact(round1.messages, projectTitle = "山海旧事", config = config)
        assertEquals(round1.messages, idempotent.messages)
        assertEquals(0, idempotent.compactedCount)
        assertEquals(round1.estimatedCharsAfter, idempotent.estimatedCharsAfter)

        // 第二轮追加新消息后再次触发重入压缩
        val appended = round1.messages + (15..22).map { idx ->
            AgentChatMessage(
                id = "m_next_$idx",
                role = if (idx % 2 == 1) AgentMessageRole.USER else AgentMessageRole.ASSISTANT,
                content = "后续轮次 $idx 对话推进。$padding",
                artifactPaths = if (idx == 16) listOf("/storage/ep02_v1.mp4") else emptyList(),
                createdAtMs = idx * 1_000L
            )
        }
        assertTrue(AgentContextCompactor.needsCompaction(appended, config))

        val round2 = AgentContextCompactor.compact(appended, projectTitle = "山海旧事", config = config)
        assertTrue(round2.compactedCount > 0)
        assertTrue(round2.estimatedCharsAfter <= config.maxTotalChars)

        // 不应堆叠多个 SYSTEM 压缩摘要，且两轮关键成片路径均应保留
        val systemSummaryCount = round2.messages.count {
            it.role == AgentMessageRole.SYSTEM && it.content.startsWith(AgentContextCompactor.SUMMARY_HEADER)
        }
        assertEquals(1, systemSummaryCount)
        assertTrue(round2.summaryMessage.contains("/storage/ep01_v1.mp4"))
        assertTrue(round2.summaryMessage.contains("/storage/ep02_v1.mp4"))
    }

    @Test
    fun emptyListAndExtremeBoundaryConfigs_areHandledSafely() {
        // 空列表
        val emptyResult = AgentContextCompactor.compact(emptyList())
        assertTrue(emptyResult.messages.isEmpty())
        assertEquals(0, emptyResult.compactedCount)
        assertEquals(0, emptyResult.estimatedCharsBefore)
        assertEquals(0, emptyResult.estimatedCharsAfter)
        assertEquals("", emptyResult.summaryMessage)
        assertFalse(AgentContextCompactor.needsCompaction(emptyList()))

        val sample = listOf(
            AgentChatMessage(
                id = "m1",
                role = AgentMessageRole.USER,
                content = "测试极端边界配置🎬🎞️".repeat(20)
            ),
            AgentChatMessage(
                id = "m2",
                role = AgentMessageRole.ASSISTANT,
                content = "回复内容🎥".repeat(20),
                reasoningContent = "长推理过程".repeat(30),
                toolInvocations = listOf(
                    AgentToolInvocation(
                        id = "tc1",
                        toolName = "test_tool",
                        displayTitle = "测试工具",
                        argumentsJson = """{"k":"v"}""",
                        status = ToolCallStatus.SUCCEEDED,
                        summary = "工具摘要".repeat(30),
                        payloadJson = """{"data":"${"x".repeat(300)}"}"""
                    )
                )
            )
        )

        // 负数与零值边界配置：绝不抛异常，且严格受控
        val zeroConfig = CompactionConfig(
            maxTotalChars = 0,
            preserveRecentMessages = -5,
            maxSingleToolSummaryChars = -1,
            maxCompactedDigestChars = -10
        )
        val zeroResult = AgentContextCompactor.compact(sample, config = zeroConfig)
        assertEquals(0, zeroResult.estimatedCharsAfter)
        assertFalse(AgentContextCompactor.needsCompaction(zeroResult.messages, zeroConfig))

        // preserveRecentMessages 大于消息总数且预算极小：仍保证输出字符数严格 <= maxTotalChars
        val tightConfig = CompactionConfig(
            maxTotalChars = 120,
            preserveRecentMessages = 50,
            maxSingleToolSummaryChars = 40,
            maxCompactedDigestChars = 60
        )
        val tightResult = AgentContextCompactor.compact(sample, config = tightConfig)
        assertTrue(tightResult.estimatedCharsAfter <= tightConfig.maxTotalChars)
        assertFalse(AgentContextCompactor.needsCompaction(tightResult.messages, tightConfig))

        // 校验头尾截断不会切碎 UTF-16 代理对（Emoji）
        val emojiText = "🎬".repeat(50)
        val truncatedEmoji = AgentContextCompactor.truncateTextHeadTail(emojiText, 30)
        assertTrue(truncatedEmoji.length <= 30)
        for (i in truncatedEmoji.indices) {
            val ch = truncatedEmoji[i]
            if (ch.isHighSurrogate()) {
                assertTrue(i + 1 < truncatedEmoji.length && truncatedEmoji[i + 1].isLowSurrogate())
            }
            if (ch.isLowSurrogate()) {
                assertTrue(i > 0 && truncatedEmoji[i - 1].isHighSurrogate())
            }
        }
    }
}
