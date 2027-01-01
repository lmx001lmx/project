package com.huangguo.drama.data.remote

import com.huangguo.drama.agent.anthropicOutputLimit
import com.huangguo.drama.agent.geminiOutputLimit
import com.huangguo.drama.domain.model.ToptoonScriptRules
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class SharedResponsePolicyTest {
    @Test
    fun rewriteKeepsCompleteFieldsWithoutInventingTruncatedDialogue() {
        val response = """<think>discard reasoning</think>
            ```json
            {"visual_prompt":"窗外下雨","dialogue":"未完成
        """.trimIndent()
        val result = Json.parseToJsonElement(LlmJsonPayloads.extractJsonObjectPayload(response)).jsonObject
        assertEquals("窗外下雨", result["visual_prompt"]?.jsonPrimitive?.content)
        assertFalse(result.containsKey("dialogue"))
    }

    @Test
    fun completeJsonAndEscapedBracesSurviveBothEntryPoints() {
        val payload = """{"dialogue":"他说：\"{保留}\"","visual_prompt":"雨夜"}"""
        val response = "<THINK>reasoning</THINK>```json\n$payload\n```"
        assertEquals(payload, LlmJsonPayloads.extractJsonObjectPayload(response))
        assertEquals(payload, LlmJsonPayloads.extractJsonPayload(response))
        assertFalse(LlmJsonPayloads.extractJsonPayloadWithStatus(response).wasTruncatedRepaired)
    }

    @Test
    fun storyboardRepairPreservesCompleteContainersOnly() {
        val response = """[{"panels":[{"visual_prompt":"雨夜"}]},{"panels":[{"visual_prompt":"截断"""
        val result = LlmJsonPayloads.extractJsonPayloadWithStatus(response)
        assertTrue(result.wasTruncatedRepaired)
        assertEquals("""[{"panels":[{"visual_prompt":"雨夜"}]}]""", result.json)
    }

    @Test
    fun shotRecoveryKeepsOnlyCompleteShotsAcrossRootShapes() {
        val shot = """{"visualPrompt":"雨夜","extraBubbles":[{"text":"等等"}]}"""
        val truncated = """[$shot,{"extraBubbles":[{"text":"截断前"}],"visualPrompt":"未完成"""
        for ((start, end) in listOf("" to "", "{\"shots\":" to "}", "{\"episodes\":[{\"shots\":" to "}]}")) {
            val result = LlmJsonPayloads.extractJsonPayloadWithStatus(start + truncated, completeShotsOnly = true)
            assertTrue(result.wasTruncatedRepaired)
            val parsed = Json.parseToJsonElement(result.json)
            assertEquals(Json.parseToJsonElement("$start[$shot]$end"), parsed)
            assertEquals(Json.parseToJsonElement("""{"episodes":[{"shots":[$shot]}]}"""), storyboardRoot(parsed, 1))
        }
        assertEquals(shot, LlmJsonPayloads.extractJsonPayload("$shot<think>未完成的思考"))
    }

    @Test
    fun chapterWrapperRetainsEpisodeNumberAndRefusalAndCannotSatisfyMultiEpisodeRequests() {
        val payload = Json.parseToJsonElement("""{"episodeNumber":37,"refusal":"policy","shots":[{"visualPrompt":"示例"}]}""")
        val normalized = storyboardRoot(payload, 1)
        assertTrue(normalized.getValue("episodes").toString().contains("\"episodeNumber\":37"))
        assertTrue(runCatching { checkStoryboardPayload(normalized, creative = false) }.isFailure)
        assertTrue(runCatching { storyboardRoot(payload, 2) }.isFailure)
    }

    @Test
    fun geminiReservesThinkingBudgetWithinTheProviderLimit() {
        assertEquals(28600, scriptMaxTokensForTarget(55))
        assertEquals(32696, geminiOutputLimit(28600, 4096))
        assertEquals(65536, geminiOutputLimit(60000, 24576))
        assertEquals(0, geminiOutputLimit(0, null))
    }

    @Test
    fun anthropicThinkingHasSpaceForTheAnswer() {
        assertEquals(8192, anthropicOutputLimit(0, 4096))
        assertEquals(28672, anthropicOutputLimit(8192, 24576))
        assertEquals(64000, anthropicOutputLimit(64000, 24576))
        assertEquals(123, anthropicOutputLimit(123, null))
        assertEquals(4096, anthropicOutputLimit(0, null))
        assertEquals(Int.MAX_VALUE, anthropicOutputLimit(0, Int.MAX_VALUE))
    }

    @Test
    fun toptoonSilentShotsFillMissingTextKeysButRejectExplicitNulls() {
        val lenient = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }
        val omitted = lenient.parseToJsonElement(
            """{"episodes":[{"episodeNumber":6,"shots":[{"visualPrompt":"她别过头","sourceIds":[],"innerMonologue":"别看我"}]}]}"""
        ).jsonObject
        val filled = normalizeStoryboardTextFields(omitted, fillMissingTextFields = true)
        checkStoryboardPayload(filled, creative = true)
        val decoded = lenient.decodeFromJsonElement(GeneratedStoryboardBundle.serializer(), filled)
        val shot = decoded.episodes.single().shots.single()
        assertEquals("", shot.dialogue)
        assertEquals("", shot.narration)
        assertEquals("别看我", shot.innerMonologue)

        val explicitNull = lenient.parseToJsonElement(
            """{"episodes":[{"shots":[{"visualPrompt":"她别过头","dialogue":null,"narration":""}]}]}"""
        ).jsonObject
        val normalizedNull = normalizeStoryboardTextFields(explicitNull, fillMissingTextFields = true)
        assertTrue(runCatching { checkStoryboardPayload(normalizedNull, creative = true) }.isFailure)

        assertTrue(runCatching { checkStoryboardPayload(omitted, creative = true) }.isFailure)
    }

    @Test
    fun sparseJsonAndPromptRulesKeepDialogueFieldsConsistent() {
        val guidance = ToptoonScriptRules.LONG_CHAPTER_SPARSE_JSON_GUIDANCE
        assertTrue(guidance.contains("dialogue"))
        assertTrue(guidance.contains("不可省略"))
        val storyboardBlock = ToptoonScriptRules.buildSharedWebtoonPromptBlock(
            enableToptoonRules = true,
            sparseJsonForLongChapter = true,
            forStoryboardDialogueSchema = true
        )
        assertTrue(storyboardBlock.contains(ToptoonScriptRules.STORYBOARD_DIALOGUE_FIELDS_GUIDANCE))
        val comicBubbleBlock = ToptoonScriptRules.buildSharedWebtoonPromptBlock(enableToptoonRules = true)
        assertFalse(comicBubbleBlock.contains(ToptoonScriptRules.STORYBOARD_DIALOGUE_FIELDS_GUIDANCE))

        val plan = NovelSourcePlan(
            source = "「好啊。」",
            mode = ChapterScriptMode.TOPTOON_VISUAL,
            chapterNumber = 6,
            baseOffset = 0,
            needsCreativeText = false
        )
        val bound = plan.bind(
            ChapterResponse(
                bundle = GeneratedStoryboardBundle(
                    episodes = listOf(
                        GeneratedEpisodeItem(
                            episodeNumber = 6,
                            shots = listOf(
                                GeneratedShotItem(
                                    visualPrompt = "恩成抬眼看向她",
                                    sourceIds = listOf("S001"),
                                    innerMonologue = "千载难逢的机会"
                                )
                            )
                        )
                    )
                ),
                truncated = false
            )
        )
        assertEquals(1, bound.bundle.episodes.single().shots.size)
        assertEquals("", bound.bundle.episodes.single().shots.single().dialogue)
        assertTrue(plan.instructions.contains("禁止省略键"))
    }
}
