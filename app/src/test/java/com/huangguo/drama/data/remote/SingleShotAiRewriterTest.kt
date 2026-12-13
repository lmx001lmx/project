package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleShotAiRewriterTest {

    private val prevShot = StoryboardShot(
        id = "shot_1",
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = 1,
        scale = ShotScale.WS,
        cameraMovement = CameraMovement.PULL_OUT,
        visualPrompt = "暴雨倾盆的摩天大厦门口，林深撑黑伞走下迈巴赫",
        dialogue = "「今晚这场局，谁也别想先离场。」",
        emotionMood = "悬疑开场"
    )

    private val currentShot = StoryboardShot(
        id = "shot_2",
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = 2,
        scale = ShotScale.MS,
        cameraMovement = CameraMovement.FIXED,
        visualPrompt = "宴会厅走廊里，林深与顾清浅擦肩而过，气氛紧张",
        dialogue = "「你居然真的敢一个人来这里？」",
        emotionMood = "高压对峙"
    )

    private val nextShot = StoryboardShot(
        id = "shot_3",
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = 3,
        scale = ShotScale.ECU,
        cameraMovement = CameraMovement.PUSH_IN,
        visualPrompt = "林深指尖轻叩桌面，亮出烫金股权转让协议",
        dialogue = "「从现在起，这里换主人了。」",
        emotionMood = "强反转"
    )

    private val rewriter = SingleShotAiRewriter()

    @Test
    fun buildRewritePrompt_includesPreviousAndNextShotContinuityAndCustomInstruction() {
        val context = ShotRewriteContext(
            projectTitle = "暴雨归来",
            episodeTitle = "第1集：撕破脸",
            previousShot = prevShot,
            currentShot = currentShot,
            nextShot = nextShot,
            characterNotes = "林深：冷静克制、黑西装；顾清浅：气场凌厉、红裙"
        )

        val prompt = rewriter.buildRewritePrompt(
            context = context,
            preset = ShotRewritePreset.CINEMATIC_CAMERA,
            customInstruction = "加入冷暖逆光对比与慢推镜头"
        )

        assertTrue(prompt.contains("暴雨归来"))
        assertTrue(prompt.contains("第1集：撕破脸"))
        assertTrue(prompt.contains("林深：冷静克制"))
        assertTrue(prompt.contains("上一镜"))
        assertTrue(prompt.contains(prevShot.visualPrompt))
        assertTrue(prompt.contains("当前待改写分镜"))
        assertTrue(prompt.contains(currentShot.visualPrompt))
        assertTrue(prompt.contains("下一镜"))
        assertTrue(prompt.contains(nextShot.visualPrompt))
        assertTrue(prompt.contains(ShotRewritePreset.CINEMATIC_CAMERA.label))
        assertTrue(prompt.contains("加入冷暖逆光对比与慢推镜头"))
    }

    @Test
    fun buildRewritePrompt_handlesMissingPreviousAndNextShotsCleanly() {
        val context = ShotRewriteContext(
            projectTitle = "独行侠客",
            episodeTitle = "第1集",
            previousShot = null,
            currentShot = currentShot,
            nextShot = null
        )

        val prompt = rewriter.buildRewritePrompt(
            context = context,
            preset = ShotRewritePreset.TIGHTEN_DIALOGUE
        )

        assertTrue(prompt.contains("上一镜：无"))
        assertTrue(prompt.contains("下一镜：无"))
        assertTrue(prompt.contains(ShotRewritePreset.TIGHTEN_DIALOGUE.label))
    }

    @Test
    fun parseRewriteResponse_parsesRawJsonSuccessfully() {
        val raw = """
            {
              "visualPrompt": "冷青走廊霓虹逆光下，镜头贴近林深肩线慢推，顾清浅侧身回眸眼神凌厉",
              "cameraMovement": "PUSH_IN",
              "dialogue": "「你敢独身赴约，倒是比我想的更有胆量。」",
              "rationale": "强化逆光剪影与推进压迫感，衔接下一镜亮出协议的爆发节点。"
            }
        """.trimIndent()

        val result = rewriter.parseRewriteResponse(raw, currentShot)

        assertTrue(result.isSuccess)
        val proposal = result.getOrThrow()
        assertEquals("冷青走廊霓虹逆光下，镜头贴近林深肩线慢推，顾清浅侧身回眸眼神凌厉", proposal.visualPrompt)
        assertEquals("PUSH_IN", proposal.cameraMovement)
        assertEquals("「你敢独身赴约，倒是比我想的更有胆量。」", proposal.dialogue)
        assertEquals("强化逆光剪影与推进压迫感，衔接下一镜亮出协议的爆发节点。", proposal.rationale)
        assertEquals(CameraMovement.PUSH_IN, proposal.resolvedCameraMovement(CameraMovement.FIXED))
    }

    @Test
    fun parseRewriteResponse_parsesMarkdownFencedJsonWithThinkBlock() {
        val raw = """
            <think>先分析前后镜的景别和情绪递进，再组织 JSON 输出。</think>
            下面给出改写后的分镜方案：
            ```json
            {
              "visualPrompt": "中近景环绕跟拍，走廊吊灯冷光映在林深眼底，顾清浅停步冷笑",
              "cameraMovement": "ORBIT",
              "dialogue": "「一个人来？你未免太自信了。」",
              "rationale": "以环绕运镜放大双人对峙张力，同时压短台词加快节奏。"
            }
            ```
        """.trimIndent()

        val result = rewriter.parseRewriteResponse(raw, currentShot)

        assertTrue(result.isSuccess)
        val proposal = result.getOrThrow()
        assertEquals("ORBIT", proposal.cameraMovement)
        assertEquals("「一个人来？你未免太自信了。」", proposal.dialogue)
        assertTrue(proposal.visualPrompt.contains("环绕跟拍"))
    }

    @Test
    fun parseRewriteResponse_fallsBackToOriginalShotForMissingOrBlankFields() {
        val partialRaw = """
            {
              "visualPrompt": "特写推进，顾清浅睫毛微颤，指节攥紧手包扣环",
              "cameraMovement": "",
              "rationale": ""
            }
        """.trimIndent()

        val result = rewriter.parseRewriteResponse(partialRaw, currentShot)

        assertTrue(result.isSuccess)
        val proposal = result.getOrThrow()
        assertEquals("特写推进，顾清浅睫毛微颤，指节攥紧手包扣环", proposal.visualPrompt)
        assertEquals(currentShot.cameraMovement.name, proposal.cameraMovement)
        assertEquals(currentShot.dialogue, proposal.dialogue)
        assertTrue(proposal.rationale.isNotBlank())
    }

    @Test
    fun parseRewriteResponse_failsOnInvalidEmptyOrUnrecognizedJson() {
        val invalidCases = listOf(
            "",
            "   ",
            "这不是一段 JSON 文本",
            "{invalid json without quotes}",
            """["not", "an", "object"]""",
            """{"unrelatedKey": "value"}"""
        )

        invalidCases.forEach { raw ->
            val result = rewriter.parseRewriteResponse(raw, currentShot)
            assertTrue("Expected failure for input: $raw", result.isFailure)
        }
    }

    @Test
    fun rewriteShot_returnsSafeFailureWhenLlmNotConfigured() = runTest {
        val context = ShotRewriteContext(
            projectTitle = "暴雨归来",
            episodeTitle = "第1集",
            previousShot = prevShot,
            currentShot = currentShot,
            nextShot = nextShot
        )
        val unconfigured = LlmModelConfig(apiKey = "", baseUrl = "https://api.deepseek.com/v1")

        val result = rewriter.rewriteShot(
            config = unconfigured,
            context = context,
            preset = ShotRewritePreset.EMOTIONAL_CLOSEUP
        )

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("未配置"))
    }

    @Test
    fun rewriteShot_executesHttpCallAndParsesChatCompletionResponse() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val llmReply = """
                {
                  "choices": [
                    {
                      "message": {
                        "content": "```json\n{\"visualPrompt\":\"低角度仰拍推进，林深步步紧逼\",\"cameraMovement\":\"PAN_UP\",\"dialogue\":\"「游戏现在才开始。」\",\"rationale\":\"仰拍强化主角压迫感\"}\n```"
                      }
                    }
                  ]
                }
            """.trimIndent()
            server.enqueue(MockResponse().setResponseCode(200).setBody(llmReply))

            val support = HttpAdapterSupport(OkHttpClient())
            val remoteRewriter = SingleShotAiRewriter(support).apply {
                defaultBudgetGate = { _, _ -> }
            }
            val config = LlmModelConfig(
                baseUrl = server.url("/v1").toString(),
                modelName = "deepseek-chat",
                apiKey = "sk-test-1234567890"
            )
            val context = ShotRewriteContext(
                projectTitle = "暴雨归来",
                episodeTitle = "第1集",
                previousShot = prevShot,
                currentShot = currentShot,
                nextShot = nextShot
            )

            val result = remoteRewriter.rewriteShot(
                config = config,
                context = context,
                preset = ShotRewritePreset.FAITHFUL_DETAIL
            )

            assertTrue(result.isSuccess)
            val proposal = result.getOrThrow()
            assertEquals("低角度仰拍推进，林深步步紧逼", proposal.visualPrompt)
            assertEquals("PAN_UP", proposal.cameraMovement)
            assertEquals("「游戏现在才开始。」", proposal.dialogue)
            assertEquals("仰拍强化主角压迫感", proposal.rationale)

            val recorded = server.takeRequest()
            assertEquals("/v1/chat/completions", recorded.path)
            assertEquals("Bearer sk-test-1234567890", recorded.getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }
}
